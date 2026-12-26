package com.github.tvbox.osc.mobile.ext.mpv

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.media.MediaCodecList
import android.os.Handler
import android.os.Looper
import android.system.Os
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import java.io.File
import com.github.tvbox.osc.player.CustomKernelPlayer
import com.github.tvbox.osc.player.TrackInfo
import com.github.tvbox.osc.player.TrackInfoBean
import com.github.tvbox.osc.util.PlayerHelper
import com.orhanobut.hawk.Hawk
import dev.jdtech.mpv.MPVLib
import dev.jdtech.mpv.MPVLib.MpvEndFileReason
import dev.jdtech.mpv.MPVLib.MpvEvent
import dev.jdtech.mpv.MPVLib.MpvFormat
import xyz.doikki.videoplayer.exo.ExoMediaSourceHelper
import xyz.doikki.videoplayer.player.AbstractPlayer
import xyz.doikki.videoplayer.player.PlaybackEventLog
import xyz.doikki.videoplayer.util.PlayerUtils
import java.util.Locale
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Koreplay 内置原生 MPV (`libmpv` + `libplacebo` `gpu-next` + `libass`) 播放内核实现。
 * 通过隔离 SONAME (`libmv*` / `libmw*` / `libmpvjni.so`) 与 Media3 (EXO) 及 IJK 在同一进程无冲突共存，
 * 同时支持在设置中配置与 IJK 的互斥或共存模式。
 */
class MpvMediaPlayer(context: Context) :
    AbstractPlayer(),
    CustomKernelPlayer,
    MPVLib.EventObserver,
    MPVLib.LogObserver {

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    private var mpv: MPVLib? = null
    private var activeVo: String = "gpu-next"
    private var activeDecodeMode: Int = 0
    private var voFallbackAttempted: Boolean = false
    private var boundSurface: Surface? = null
    private var surfaceWidth: Int = 0
    private var surfaceHeight: Int = 0

    private var dataSourceUrl: String = ""
    private var dataSourceHeaders: Map<String, String> = emptyMap()
    @Volatile private var pendingLoadUrl: String = ""
    @Volatile private var startedHeadless: Boolean = false

    private val headlessLoadFallback = Runnable {
        val url = pendingLoadUrl
        if (url.isNotEmpty() && loadActive) {
            pendingLoadUrl = ""
            startedHeadless = boundSurface == null || boundSurface?.isValid != true
            dispatchLoadFile(url)
        }
    }

    private fun ensureAndroidFontconfig() {
        runCatching {
            val mpvDir = File(appContext.filesDir, "mpv").apply { mkdirs() }
            val cacheDir = File(appContext.cacheDir, "mpv_fontconfig").apply { mkdirs() }
            val confFile = File(mpvDir, "fonts.conf")
            if (!confFile.exists() || confFile.length() < 64L) {
                confFile.writeText(
                    """
                    <?xml version="1.0"?>
                    <!DOCTYPE fontconfig SYSTEM "urn:fontconfig:fonts.dtd">
                    <fontconfig>
                        <dir>/system/fonts</dir>
                        <cachedir>${cacheDir.absolutePath}</cachedir>
                        <alias>
                            <family>sans-serif</family>
                            <prefer>
                                <family>HarmonyOS Sans SC</family>
                                <family>Noto Sans CJK SC</family>
                                <family>Droid Sans Fallback</family>
                                <family>Roboto</family>
                            </prefer>
                        </alias>
                    </fontconfig>
                    """.trimIndent(),
                )
            }
            Os.setenv("FONTCONFIG_FILE", confFile.absolutePath, true)
            Os.setenv("FONTCONFIG_PATH", mpvDir.absolutePath, true)
        }
    }

    @Volatile private var prepared = false
    @Volatile private var renderingStarted = false
    @Volatile private var paused = false
    @Volatile private var buffering = false
    @Volatile private var loadActive = false
    @Volatile private var positionMs: Long = 0L
    @Volatile private var durationMs: Long = 0L
    @Volatile private var cacheAheadSec: Double = 0.0
    @Volatile private var currentSpeed: Float = 1.0f
    @Volatile private var videoW: Int = 0
    @Volatile private var videoH: Int = 0
    @Volatile private var displayW: Int = 0
    @Volatile private var displayH: Int = 0
    @Volatile private var doviP5SwFallbackActive: Boolean = false

    private val deviceHasNativeDoviDecoder: Boolean by lazy {
        runCatching {
            MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.any { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals("video/dolby-vision", ignoreCase = true) }
            }
        }.getOrDefault(false)
    }

    private val pendingExternalSubs = ConcurrentLinkedQueue<Triple<String, String, Boolean>>()

    override fun initPlayer() {
        ensureAndroidFontconfig()
        val decodeMode = Hawk.get(PlayerHelper.KEY_MPV_DECODE_MODE, 0)
        activeDecodeMode = decodeMode
        activeVo = if (decodeMode == 1) "mediacodec_embed" else "gpu-next"
        voFallbackAttempted = false
        startedHeadless = false

        val instance = MPVLib.create(appContext)
        instance.setOptionString("config", "no")
        instance.setOptionString("osc", "no")
        instance.setOptionString("input-default-bindings", "no")
        instance.setOptionString("input-vo-keyboard", "no")
        instance.setOptionString("idle", "yes")
        instance.setOptionString("keep-open", "yes")
        instance.setOptionString("tls-verify", "no")
        instance.setOptionString("ao", "audiotrack,opensles")
        // 统一将 5.1 EAC3 / 7.1 TrueHD 环绕声下混为双声道立体声，避免部分手机 AudioTrack 多声道静音或欠载
        instance.setOptionString("audio-channels", "stereo")
        instance.setOptionString("cache", "yes")
        instance.setOptionString("demuxer-max-bytes", (64 * 1024 * 1024).toString())
        instance.setOptionString("demuxer-max-back-bytes", (16 * 1024 * 1024).toString())
        instance.setOptionString("sub-auto", "fuzzy")
        instance.setOptionString("sub-ass", "yes")
        instance.setOptionString("sub-fonts-dir", "/system/fonts")
        instance.setOptionString("sub-font", "sans-serif")
        instance.setOptionString("slang", "zh-Hans,zh-CN,chi,chs,zh,zho,zh-Hant,cht")
        instance.setOptionString("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1")
        // 初始化时尚未挂载 Android Surface (wid)，必须先以 vo=null 启动，等 Surface 就绪后再激活渲染器
        instance.setOptionString("vo", "null")

        when (decodeMode) {
            1 -> {
                instance.setOptionString("hwdec", "mediacodec")
            }
            2 -> {
                instance.setOptionString("gpu-context", "android")
                instance.setOptionString("opengl-es", "yes")
                instance.setOptionString("hwdec", "no")
                instance.setOptionString("vd-lavc-threads", "0")
                instance.setOptionString("tone-mapping", "spline")
            }
            else -> {
                instance.setOptionString("gpu-context", "android")
                instance.setOptionString("opengl-es", "yes")
                instance.setOptionString("hwdec", "mediacodec-copy")
                instance.setOptionString("vd-lavc-threads", "0")
                instance.setOptionString("tone-mapping", "spline")
            }
        }

        instance.init()
        instance.requestLogMessages("info")
        instance.addObserver(this)
        instance.addLogObserver(this)

        instance.observeProperty("time-pos", MpvFormat.MPV_FORMAT_DOUBLE)
        instance.observeProperty("duration", MpvFormat.MPV_FORMAT_DOUBLE)
        instance.observeProperty("pause", MpvFormat.MPV_FORMAT_FLAG)
        instance.observeProperty("paused-for-cache", MpvFormat.MPV_FORMAT_FLAG)
        instance.observeProperty("eof-reached", MpvFormat.MPV_FORMAT_FLAG)
        instance.observeProperty("demuxer-cache-time", MpvFormat.MPV_FORMAT_DOUBLE)
        instance.observeProperty("video-params/w", MpvFormat.MPV_FORMAT_INT64)
        instance.observeProperty("video-params/h", MpvFormat.MPV_FORMAT_INT64)
        instance.observeProperty("video-params/dw", MpvFormat.MPV_FORMAT_INT64)
        instance.observeProperty("video-params/dh", MpvFormat.MPV_FORMAT_INT64)
        instance.observeProperty("video-params/rotate", MpvFormat.MPV_FORMAT_INT64)

        mpv = instance
        PlaybackEventLog.log("MPV 内核已初始化 (${describeKernelMode()})")
    }

    override fun describeKernelMode(): String = when (activeDecodeMode) {
        1 -> "硬解直通 mediacodec_embed"
        2 -> "软解 + gpu-next (libplacebo)"
        else -> "硬解 mediacodec-copy + gpu-next (libplacebo)"
    }

    override fun setDataSource(path: String?, headers: MutableMap<String, String>?) {
        dataSourceUrl = path?.trim().orEmpty()
        dataSourceHeaders = headers?.toMap().orEmpty()
        prepared = false
        renderingStarted = false
        buffering = false
        positionMs = 0L
        durationMs = 0L
        videoW = 0
        videoH = 0
        displayW = 0
        displayH = 0
        pendingExternalSubs.clear()
    }

    override fun setDataSource(fd: AssetFileDescriptor?) = Unit

    override fun prepareAsync() {
        val instance = mpv ?: return
        val url = dataSourceUrl
        if (url.isEmpty()) {
            mainHandler.post { mPlayerEventListener?.onError() }
            return
        }
        mainHandler.removeCallbacks(headlessLoadFallback)
        pendingLoadUrl = ""
        startedHeadless = false
        loadActive = true
        prepared = false
        renderingStarted = false
        voFallbackAttempted = false
        if (doviP5SwFallbackActive) {
            doviP5SwFallbackActive = false
            if (activeDecodeMode == 0) {
                instance.setPropertyString("hwdec", "mediacodec-copy")
            }
        }

        val realHeaders = dataSourceHeaders.entries.filter { (k, v) ->
            k.isNotBlank() && v.isNotBlank() &&
                !k.equals(ExoMediaSourceHelper.HEADER_FORMAT, ignoreCase = true) &&
                !k.startsWith("X-Koreplay-", ignoreCase = true)
        }
        var uaSet = false
        instance.command(arrayOf("change-list", "http-header-fields", "clr", ""))
        for ((k, v) in realHeaders) {
            if (k.equals("User-Agent", ignoreCase = true)) {
                instance.setPropertyString("user-agent", v)
                uaSet = true
            } else if (k.equals("Referer", ignoreCase = true)) {
                instance.setPropertyString("referrer", v)
            }
            // 使用 change-list append 逐项注入，完整保留 Emby X-Emby-Authorization / Cookie / UA 内的原始逗号
            instance.command(arrayOf("change-list", "http-header-fields", "append", "$k: $v"))
        }
        if (!uaSet) {
            instance.setPropertyString("user-agent", "Koreplay/1.6.0 (Android; libmpv)")
        }

        val startPos = startPosition
        if (startPos > 0L && !isLive) {
            instance.setPropertyString("start", String.format(Locale.US, "%.3f", startPos / 1000.0))
            markStartPositionApplied()
        } else {
            instance.setPropertyString("start", "none")
        }

        if (currentSpeed != 1.0f) {
            instance.setPropertyDouble("speed", currentSpeed.toDouble())
        }

        paused = false
        instance.setPropertyBoolean("pause", false)

        val surface = boundSurface
        if (surface != null && surface.isValid) {
            instance.setPropertyString("vo", activeVo)
            dispatchLoadFile(url)
        } else {
            // 等待紧随 addDisplay() 之后的下一帧 SurfaceView.surfaceCreated 再触发 loadfile，确保首帧即拥有有效 wid
            pendingLoadUrl = url
            mainHandler.postDelayed(headlessLoadFallback, 450L)
        }
    }

    private fun dispatchLoadFile(url: String) {
        val instance = mpv ?: return
        Log.i("Koreplay-MPV", "loadfile vo=${instance.getPropertyString("vo")} hwdec=${instance.getPropertyString("hwdec")} url=$url")
        instance.command(arrayOf("loadfile", url, "replace"))
    }

    override fun start() {
        val instance = mpv ?: return
        if (instance.getPropertyBoolean("eof-reached") == true) {
            instance.setPropertyDouble("time-pos", 0.0)
        }
        paused = false
        instance.setPropertyBoolean("pause", false)
    }

    override fun pause() {
        val instance = mpv ?: return
        paused = true
        instance.setPropertyBoolean("pause", true)
    }

    override fun stop() {
        mainHandler.removeCallbacks(headlessLoadFallback)
        pendingLoadUrl = ""
        loadActive = false
        prepared = false
        renderingStarted = false
        mpv?.command(arrayOf("stop"))
    }

    override fun reset() {
        mainHandler.removeCallbacks(headlessLoadFallback)
        pendingLoadUrl = ""
        loadActive = false
        prepared = false
        renderingStarted = false
        buffering = false
        positionMs = 0L
        durationMs = 0L
        pendingExternalSubs.clear()
        mpv?.command(arrayOf("stop"))
    }

    override fun keepRenderViewOnReset(): Boolean = true

    override fun isPlaying(): Boolean = prepared && !paused

    override fun seekTo(time: Long) {
        val instance = mpv ?: return
        if (isLive || time < 0L) return
        positionMs = time
        val sec = String.format(Locale.US, "%.3f", time / 1000.0)
        if (prepared) {
            instance.command(arrayOf("seek", sec, "absolute"))
        } else {
            instance.setPropertyString("start", sec)
            markStartPositionApplied()
        }
    }

    override fun release() {
        mainHandler.removeCallbacks(headlessLoadFallback)
        pendingLoadUrl = ""
        loadActive = false
        prepared = false
        renderingStarted = false
        pendingExternalSubs.clear()
        val instance = mpv
        mpv = null
        if (instance != null) {
            runCatching {
                instance.removeObserver(this)
                instance.removeLogObserver(this)
            }
            runCatching {
                if (boundSurface != null) {
                    instance.setPropertyString("vo", "null")
                    instance.detachSurface()
                }
            }
            boundSurface = null
            runCatching { instance.destroy() }
        }
    }

    override fun getCurrentPosition(): Long = positionMs

    override fun getDuration(): Long = durationMs

    override fun getBufferedPercentage(): Int {
        val dur = durationMs
        if (dur <= 0L) return 0
        val bufferedMs = if (cacheAheadSec > 0.0) {
            (cacheAheadSec * 1000.0).toLong()
        } else {
            positionMs
        }
        return ((bufferedMs.coerceAtLeast(positionMs) * 100L) / dur).toInt().coerceIn(0, 100)
    }

    override fun setSurface(surface: Surface?) {
        val instance = mpv ?: return
        if (surface == null || !surface.isValid) {
            if (boundSurface != null) {
                runCatching {
                    instance.setPropertyString("vo", "null")
                    instance.detachSurface()
                }
                boundSurface = null
            }
            return
        }
        val surfaceChanged = boundSurface !== surface
        if (surfaceChanged) {
            if (boundSurface != null) {
                runCatching {
                    instance.setPropertyString("vo", "null")
                    instance.detachSurface()
                }
            }
            boundSurface = surface
            instance.attachSurface(surface)
        }
        if (surfaceWidth > 0 && surfaceHeight > 0) {
            instance.setPropertyString("android-surface-size", "${surfaceWidth}x${surfaceHeight}")
        }
        if (surfaceChanged || instance.getPropertyString("vo") != activeVo) {
            instance.setPropertyString("vo", activeVo)
            // 仅当此前确实以无头 vo=null 先行启动过播放时，才通过重绑 vid 激活视频输出，避免全屏旋转时重建 4K 硬解器
            if (startedHeadless && prepared && pendingLoadUrl.isEmpty()) {
                startedHeadless = false
                val curVid = instance.getPropertyString("vid")
                if (!curVid.isNullOrBlank() && curVid != "no") {
                    instance.setPropertyString("vid", "no")
                    instance.setPropertyString("vid", curVid)
                }
            }
        }
        val pending = pendingLoadUrl
        if (pending.isNotEmpty() && loadActive) {
            mainHandler.removeCallbacks(headlessLoadFallback)
            pendingLoadUrl = ""
            startedHeadless = false
            dispatchLoadFile(pending)
        }
    }

    override fun setDisplay(holder: SurfaceHolder?) {
        if (holder == null) {
            setSurface(null)
            return
        }
        val frame = holder.surfaceFrame
        val w = frame?.width() ?: 0
        val h = frame?.height() ?: 0
        if (w > 0 && h > 0 && (w != surfaceWidth || h != surfaceHeight)) {
            surfaceWidth = w
            surfaceHeight = h
            mpv?.setPropertyString("android-surface-size", "${w}x${h}")
        }
        setSurface(holder.surface)
    }

    override fun setVolume(v1: Float, v2: Float) {
        val avg = ((v1 + v2) * 0.5f).coerceIn(0f, 1f)
        mpv?.setPropertyDouble("volume", (avg * 100.0f).toDouble())
        mpv?.setPropertyBoolean("mute", avg <= 0.001f)
    }

    override fun setLooping(isLooping: Boolean) {
        mpv?.setPropertyString("loop-file", if (isLooping) "inf" else "no")
    }

    override fun setOptions() = Unit

    override fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.25f, 4.0f)
        currentSpeed = clamped
        mpv?.setPropertyDouble("speed", clamped.toDouble())
    }

    override fun getSpeed(): Float = currentSpeed

    override fun getTcpSpeed(): Long = PlayerUtils.getNetSpeed(appContext)

    // ====================== CustomKernelPlayer 轨道与外挂字幕接口 ======================

    override fun getTrackInfo(): TrackInfo {
        val info = TrackInfo()
        val instance = mpv ?: return info
        val count = instance.getPropertyInt("track-list/count") ?: 0
        for (i in 0 until count) {
            val type = instance.getPropertyString("track-list/$i/type").orEmpty()
            val id = instance.getPropertyInt("track-list/$i/id") ?: continue
            val title = instance.getPropertyString("track-list/$i/title").orEmpty()
            val lang = instance.getPropertyString("track-list/$i/lang").orEmpty()
            val codec = instance.getPropertyString("track-list/$i/codec").orEmpty()
            val selected = instance.getPropertyBoolean("track-list/$i/selected") == true

            val labelParts = buildList {
                if (title.isNotBlank()) add(title)
                if (lang.isNotBlank() && !title.contains(lang, ignoreCase = true)) add(lang)
                if (codec.isNotBlank()) add(codec.uppercase(Locale.ROOT))
            }
            val bean = TrackInfoBean().apply {
                trackId = id
                index = i
                language = lang
                name = labelParts.joinToString(" · ").ifBlank { "轨道 $id" }
                this.selected = selected
                bitmapSubtitle = codec.contains("pgs", true) || codec.contains("dvd", true)
            }
            when (type) {
                "audio" -> info.addAudio(bean)
                "video" -> info.addVideo(bean)
                "sub" -> info.addSubtitle(bean)
            }
        }
        return info
    }

    override fun selectTrack(trackType: Int, bean: TrackInfoBean?) {
        val instance = mpv ?: return
        val idStr = bean?.trackId?.toString() ?: "no"
        when (trackType) {
            CustomKernelPlayer.TRACK_AUDIO -> instance.setPropertyString("aid", idStr)
            CustomKernelPlayer.TRACK_VIDEO -> instance.setPropertyString("vid", idStr)
            CustomKernelPlayer.TRACK_SUBTITLE -> {
                instance.setPropertyString("sid", idStr)
                instance.setPropertyBoolean("sub-visibility", bean != null)
            }
        }
    }

    override fun setSubtitleVisible(visible: Boolean) {
        mpv?.setPropertyBoolean("sub-visibility", visible)
    }

    override fun setSubtitleDelayMs(delayMs: Long) {
        mpv?.setPropertyDouble("sub-delay", delayMs / 1000.0)
    }

    override fun addExternalSubtitle(url: String?, title: String?, select: Boolean) {
        val cleanUrl = url?.trim().orEmpty()
        if (cleanUrl.isEmpty()) return
        val instance = mpv
        if (instance == null || !prepared) {
            pendingExternalSubs.add(Triple(cleanUrl, title.orEmpty(), select))
            return
        }
        val mode = if (select) "select" else "auto"
        val subTitle = title?.trim().orEmpty()
        if (subTitle.isNotEmpty()) {
            instance.command(arrayOf("sub-add", cleanUrl, mode, subTitle))
        } else {
            instance.command(arrayOf("sub-add", cleanUrl, mode))
        }
        if (select) {
            instance.setPropertyBoolean("sub-visibility", true)
        }
    }

    private fun flushPendingExternalSubs() {
        val instance = mpv ?: return
        while (true) {
            val item = pendingExternalSubs.poll() ?: break
            val mode = if (item.third) "select" else "auto"
            if (item.second.isNotBlank()) {
                instance.command(arrayOf("sub-add", item.first, mode, item.second))
            } else {
                instance.command(arrayOf("sub-add", item.first, mode))
            }
            if (item.third) {
                instance.setPropertyBoolean("sub-visibility", true)
            }
        }
    }

    // ====================== MPV 事件与属性监听 ======================

    override fun event(eventId: Int) {
        when (eventId) {
            MpvEvent.MPV_EVENT_FILE_LOADED -> {
                if (!loadActive) return
                prepared = true
                flushPendingExternalSubs()
                syncDolbyVisionP5ColorFilter()
                mainHandler.post {
                    if (!loadActive) return@post
                    mPlayerEventListener?.onPrepared()
                    notifyRenderingStartIfNeeded()
                }
            }
            MpvEvent.MPV_EVENT_VIDEO_RECONFIG -> {
                if (!loadActive) return
                syncDolbyVisionP5ColorFilter()
            }
            MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                if (!loadActive) return
                mainHandler.post {
                    if (!loadActive) return@post
                    if (buffering) {
                        buffering = false
                        mPlayerEventListener?.onInfo(MEDIA_INFO_BUFFERING_END, bufferedPercentage)
                    }
                    notifyRenderingStartIfNeeded()
                }
            }
        }
    }

    override fun eventEndFile(reason: Int, error: Int) {
        if (!loadActive) return
        when (reason) {
            MpvEndFileReason.MPV_END_FILE_REASON_EOF -> {
                mainHandler.post {
                    if (loadActive) mPlayerEventListener?.onCompletion()
                }
            }
            MpvEndFileReason.MPV_END_FILE_REASON_ERROR -> {
                // error == -14 为 MPV_ERROR_VO_INIT_FAILED：若 gpu-next 在个别驱动上初始化失败，自动降级至经典 gpu 渲染器重试一次
                if (error == -14 && activeVo == "gpu-next" && !voFallbackAttempted && dataSourceUrl.isNotEmpty()) {
                    voFallbackAttempted = true
                    activeVo = "gpu"
                    Log.w("Koreplay-MPV", "gpu-next VO init failed, falling back to vo=gpu")
                    mainHandler.post {
                        val instance = mpv ?: return@post
                        if (!loadActive) return@post
                        if (boundSurface?.isValid == true) {
                            instance.setPropertyString("vo", activeVo)
                        }
                        dispatchLoadFile(dataSourceUrl)
                    }
                    return
                }
                Log.e("Koreplay-MPV", "MPV end-file error=$error url=$dataSourceUrl")
                PlaybackEventLog.log("MPV 播放错误 code=$error")
                mainHandler.post {
                    if (loadActive) mPlayerEventListener?.onError()
                }
            }
        }
    }

    override fun eventProperty(property: String, value: Double) {
        when (property) {
            "time-pos" -> if (value >= 0.0) positionMs = (value * 1000.0).toLong()
            "duration" -> if (value > 0.0) durationMs = (value * 1000.0).toLong()
            "demuxer-cache-time" -> if (value >= 0.0) cacheAheadSec = value
        }
    }

    override fun eventProperty(property: String, value: Boolean) {
        when (property) {
            "pause" -> paused = value
            "paused-for-cache" -> {
                if (!prepared || !loadActive) return
                mainHandler.post {
                    if (!loadActive) return@post
                    if (value && !buffering) {
                        buffering = true
                        mPlayerEventListener?.onInfo(MEDIA_INFO_BUFFERING_START, bufferedPercentage)
                    } else if (!value && buffering) {
                        buffering = false
                        mPlayerEventListener?.onInfo(MEDIA_INFO_BUFFERING_END, bufferedPercentage)
                    }
                }
            }
            "eof-reached" -> {
                if (value && prepared && loadActive) {
                    mainHandler.post {
                        if (loadActive) mPlayerEventListener?.onCompletion()
                    }
                }
            }
        }
    }

    override fun eventProperty(property: String, value: Long) {
        when (property) {
            "video-params/w" -> {
                videoW = value.toInt()
                dispatchVideoSize()
            }
            "video-params/h" -> {
                videoH = value.toInt()
                dispatchVideoSize()
            }
            "video-params/dw" -> {
                displayW = value.toInt()
                dispatchVideoSize()
            }
            "video-params/dh" -> {
                displayH = value.toInt()
                dispatchVideoSize()
            }
            "video-params/rotate" -> {
                val rot = value.toInt()
                if (rot > 0) {
                    mainHandler.post {
                        mPlayerEventListener?.onInfo(MEDIA_INFO_VIDEO_ROTATION_CHANGED, rot)
                    }
                }
            }
        }
    }

    /**
     * 当处于默认 `硬解 + GPU` (`mediacodec-copy` + `gpu-next`) 模式且本机无原生 `video/dolby-vision` 解码器时：
     * - 普通 H.264 / HEVC / HDR10 / 杜比视界 Profile 8 片源保持 `mediacodec-copy` 硬件解码；
     * - 纯杜比视界 Profile 5 (`IPTPQc2` + 动态 3D MMR RPU) 片源因 Android MediaCodec 会丢弃 `NAL_UNSPEC62` RPU 元数据导致偏绿偏紫，
     *   自动切至多核 NEON `libavcodec` 解码以提取逐帧完整 RPU 与 3D MMR 曲线，交由 `gpu-next` (`libplacebo`) 原生 `pl_shader_dovi_reshape` 精确还原色彩。
     */
    private fun syncDolbyVisionP5ColorFilter() {
        val instance = mpv ?: return
        if (activeDecodeMode != 0 || deviceHasNativeDoviDecoder) return
        val dvProfile = instance.getPropertyInt("current-tracks/video/dolby-vision-profile") ?: 0
        if (dvProfile == 5 && !doviP5SwFallbackActive) {
            doviP5SwFallbackActive = true
            Log.i("Koreplay-MPV", "DoVi Profile 5 detected without hardware DoVi codec: enabling native RPU + libplacebo 3D MMR pipeline")
            instance.setPropertyString("hwdec", "no")
        }
    }

    private fun dispatchVideoSize() {
        val w = if (displayW > 0) displayW else videoW
        val h = if (displayH > 0) displayH else videoH
        if (w <= 0 || h <= 0) return
        mainHandler.post {
            if (!loadActive) return@post
            mPlayerEventListener?.onVideoSizeChanged(w, h)
            notifyRenderingStartIfNeeded()
        }
    }

    private fun notifyRenderingStartIfNeeded() {
        if (!renderingStarted && prepared && !paused) {
            renderingStarted = true
            mPlayerEventListener?.onInfo(MEDIA_INFO_RENDERING_START, 0)
        }
    }

    override fun logMessage(prefix: String, level: Int, text: String) {
        val clean = text.trim()
        if (clean.isNotEmpty()) {
            Log.w("Koreplay-MPV", "[$prefix] $clean")
        }
    }
}
