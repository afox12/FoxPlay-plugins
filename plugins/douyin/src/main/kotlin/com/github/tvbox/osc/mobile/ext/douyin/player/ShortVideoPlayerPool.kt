package com.github.tvbox.osc.mobile.ext.douyin.player

import android.content.Context
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoItem
import com.github.tvbox.osc.mobile.ext.douyin.model.ShortVideoPlayerConfig
import com.github.tvbox.osc.player.MyVideoView
import com.github.tvbox.osc.util.HawkConfig
import com.github.tvbox.osc.util.PlayerHelper
import com.orhanobut.hawk.Hawk
import org.json.JSONObject
import xyz.doikki.videoplayer.player.VideoView
import xyz.doikki.videoplayer.render.IRenderView
import xyz.doikki.videoplayer.render.RenderViewFactory
import xyz.doikki.videoplayer.render.TextureRenderView

data class ShortDecoderOption(val mode: Int, val label: String)

fun availableShortDecoderOptions(): List<ShortDecoderOption> = buildList {
    add(ShortDecoderOption(1, "Media3 (推荐)"))
    add(ShortDecoderOption(0, "跟随宿主默认"))
    if (PlayerHelper.isIjkEnabled()) {
        add(ShortDecoderOption(2, "IJK 硬解"))
        add(ShortDecoderOption(3, "IJK 软解"))
    }
    if (PlayerHelper.isMpvEnabled()) {
        add(ShortDecoderOption(4, "MPV 内核"))
    }
}

val ShortScaleOptions = listOf(
    0 to "智能（竖屏铺满 · 横屏居中）",
    1 to "等比适应屏幕",
    2 to "居中裁剪铺满",
)

/**
 * 单条短视频解码槽位：
 * - 强制使用 TextureRenderView（pr = 0）支持后台预热后再挂载至 VerticalPager 页面（onSurfaceTextureAvailable 自动绑定 Surface）
 * - 通过 onSurfaceTextureUpdated 精确感知真实视频像素首帧出画，杜绝「只有声音无画面但隐藏了封面或一直转圈」
 * - 内置有声无画自愈守护：若音频已推进但画面纹理超时未刷新，自动重建渲染解码流
 */
class ShortVideoSlotHolder(
    private val appContext: Context,
    val item: ShortVideoItem,
    initialConfig: ShortVideoPlayerConfig,
    preferredQualityId: String = "",
) {
    val container = FrameLayout(appContext)
    val videoView = MyVideoView(appContext)
    private val mainHandler = Handler(Looper.getMainLooper())

    var playState by mutableIntStateOf(VideoView.STATE_IDLE)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var isBuffering by mutableStateOf(true)
        private set
    /** 真实视频帧已在 TextureView 上完成至少一次纹理更新（MPV SurfaceView 模式下由 STATE_PLAYING 驱动） */
    var firstFrameReady by mutableStateOf(false)
        private set
    var pausedByUser by mutableStateOf(false)
        private set
    var positionMs by mutableLongStateOf(0L)
        private set
    var durationMs by mutableLongStateOf(item.durationMs.coerceAtLeast(0L))
        private set
    var tcpSpeedBytes by mutableLongStateOf(0L)
        private set
    var videoWidth by mutableIntStateOf(item.width)
        private set
    var videoHeight by mutableIntStateOf(item.height)
        private set
    var activeQualityId by mutableStateOf(preferredQualityId)
        private set
    var errorMessage by mutableStateOf("")
        private set

    var onPlaybackCompleted: (() -> Unit)? = null
    var onFirstFrameRendered: (() -> Unit)? = null

    private var config: ShortVideoPlayerConfig = initialConfig
    private var candidates: List<Pair<String, Map<String, String>>> =
        item.allCandidateUrls(preferredQualityId, initialConfig.preferHevc)
    private var candidateIndex = 0
    private var foregroundWanted = false
    private var currentSpeed = initialConfig.defaultSpeed
    private var boostActive = false
    private var startedPrepared = false
    private var usingTextureCallback = true
    private var videoRecoveryAttempted = false
    private var foregroundActivatedAtMs = 0L
    var released by mutableStateOf(false)
        private set

    private val progressRunnable = object : Runnable {
        override fun run() {
            if (released || !foregroundWanted) return
            val pos = videoView.currentPosition.coerceAtLeast(0L)
            val dur = videoView.duration.coerceAtLeast(0L)
            if (pos > 0L || firstFrameReady) positionMs = pos
            if (dur > 0L) durationMs = dur
            tcpSpeedBytes = videoView.tcpSpeed.coerceAtLeast(0L)
            isPlaying = videoView.isPlaying
            syncDimensionsAndScale()

            // 有声无画自愈检测：若音频已推进超过 2.2s 且前台驻留超过 2.5s 仍未收到任何画面帧纹理，自动重建当前流一次
            if (!firstFrameReady &&
                !pausedByUser &&
                !videoRecoveryAttempted &&
                pos >= 2_200L &&
                foregroundActivatedAtMs > 0L &&
                System.currentTimeMillis() - foregroundActivatedAtMs >= 2_500L
            ) {
                videoRecoveryAttempted = true
                recoverVideoDecoderSurface()
                return
            }

            mainHandler.postDelayed(this, 120L)
        }
    }

    private val stallFailoverRunnable = Runnable {
        if (!released && !firstFrameReady && candidateIndex + 1 < candidates.size) {
            candidateIndex++
            prepareCurrentCandidate(autoStart = foregroundWanted && !pausedByUser)
        }
    }

    init {
        container.setBackgroundColor(Color.BLACK)
        container.addView(
            videoView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            ),
        )
        videoView.setProgressManager(null)
        applyDecoderConfiguration(initialConfig)

        videoView.addOnStateChangeListener(
            object : VideoView.OnStateChangeListener {
                override fun onPlayerStateChanged(playerState: Int) = Unit

                override fun onPlayStateChanged(state: Int) {
                    if (released) return
                    playState = state
                    when (state) {
                        VideoView.STATE_PREPARING, VideoView.STATE_BUFFERING -> {
                            if (!firstFrameReady) {
                                isBuffering = true
                            }
                        }

                        VideoView.STATE_PREPARED -> {
                            mainHandler.removeCallbacks(stallFailoverRunnable)
                            syncDimensionsAndScale()
                            val dur = videoView.duration.coerceAtLeast(0L)
                            if (dur > 0L) durationMs = dur
                            applyEffectiveSpeed()
                            if (!foregroundWanted || pausedByUser) {
                                videoView.setMute(true)
                                videoView.pause()
                                isPlaying = false
                                isBuffering = false
                            } else {
                                videoView.setMute(false)
                                videoView.start()
                            }
                        }

                        VideoView.STATE_PLAYING, VideoView.STATE_BUFFERED -> {
                            mainHandler.removeCallbacks(stallFailoverRunnable)
                            syncDimensionsAndScale()
                            if (!usingTextureCallback) {
                                markFirstFrameReady()
                            }
                            if (!foregroundWanted || pausedByUser) {
                                videoView.setMute(true)
                                videoView.pause()
                                isPlaying = false
                                isBuffering = false
                            } else {
                                videoView.setMute(false)
                                isPlaying = videoView.isPlaying || state == VideoView.STATE_PLAYING
                                if (firstFrameReady) isBuffering = false
                            }
                        }

                        VideoView.STATE_PAUSED -> {
                            isPlaying = false
                            isBuffering = false
                        }

                        VideoView.STATE_PLAYBACK_COMPLETED -> {
                            if (foregroundWanted && !pausedByUser) {
                                if (config.autoPlayNext && onPlaybackCompleted != null) {
                                    onPlaybackCompleted?.invoke()
                                } else {
                                    videoView.replay(true)
                                }
                            }
                        }

                        VideoView.STATE_ERROR -> {
                            mainHandler.removeCallbacks(stallFailoverRunnable)
                            if (candidateIndex + 1 < candidates.size) {
                                candidateIndex++
                                prepareCurrentCandidate(autoStart = foregroundWanted && !pausedByUser)
                            } else {
                                isBuffering = false
                                isPlaying = false
                                errorMessage = "视频流加载失败，请点击重试或切换画质"
                            }
                        }
                    }
                }
            },
        )
    }

    private fun markFirstFrameReady() {
        if (released) return
        if (!firstFrameReady) {
            firstFrameReady = true
            isBuffering = false
            onFirstFrameRendered?.invoke()
        } else {
            isBuffering = false
        }
    }

    private fun recoverVideoDecoderSurface() {
        if (released) return
        val resumePos = videoView.currentPosition.coerceAtLeast(0L)
        runCatching { videoView.release() }
        applyDecoderConfiguration(config)
        if (resumePos > 300L) {
            videoView.skipPositionWhenPlay(resumePos.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }
        prepareCurrentCandidate(autoStart = foregroundWanted && !pausedByUser)
        if (foregroundWanted) {
            mainHandler.postDelayed(progressRunnable, 200L)
        }
    }

    fun resolvesToMpv(cfg: ShortVideoPlayerConfig = config): Boolean =
        cfg.decoderMode == 4 && PlayerHelper.isMpvEnabled()

    private fun applyDecoderConfiguration(cfg: ShortVideoPlayerConfig) {
        val defaultPl = Hawk.get(HawkConfig.PLAY_TYPE, PlayerHelper.PLAY_TYPE_EXO)
            .let {
                // 竖屏上下滑信息流在「默认」档自动避开单实例 SurfaceView 的 MPV，优先采用支持 TextureView 预热的 Media3
                if (it == 0 || it == PlayerHelper.PLAY_TYPE_MPV) PlayerHelper.PLAY_TYPE_EXO else it
            }
        val (pl, ijkMode) = when (cfg.decoderMode) {
            1 -> PlayerHelper.PLAY_TYPE_EXO to "硬解码"
            2 -> PlayerHelper.PLAY_TYPE_IJK to "硬解码"
            3 -> PlayerHelper.PLAY_TYPE_IJK to "软解码"
            4 -> PlayerHelper.PLAY_TYPE_MPV to "硬解码"
            else -> defaultPl to Hawk.get(HawkConfig.IJK_CODEC, "硬解码")
        }
        val isMpv = pl == PlayerHelper.PLAY_TYPE_MPV && PlayerHelper.isMpvEnabled()
        usingTextureCallback = !isMpv
        // PlayerHelper 中 pr=0 为 TextureRenderViewFactory，pr=1 为 SurfaceRenderViewFactory；
        // VerticalPager 滑动流必须使用 TextureView (pr=0)，确保离屏预加载挂载后自动绑定 SurfaceTexture 且不穿透图层
        val renderType = if (isMpv) 1 else 0
        val effectiveScale = computeVideoViewScale(cfg.scaleMode)
        val cfgJson = JSONObject()
            .put("pl", pl)
            .put("ijk", ijkMode)
            .put("pr", renderType)
            .put("sc", effectiveScale)
        PlayerHelper.updateCfg(videoView, cfgJson)

        if (!isMpv) {
            videoView.setRenderViewFactory(
                object : RenderViewFactory() {
                    override fun createRenderView(context: Context): IRenderView = FrameAwareTextureRenderView(context)
                },
            )
        }
        videoView.setLooping(!cfg.autoPlayNext)
    }

    private inner class FrameAwareTextureRenderView(context: Context) : TextureRenderView(context) {
        override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
            super.onSurfaceTextureAvailable(surfaceTexture, width, height)
            syncDimensionsAndScale()
        }

        override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
            super.onSurfaceTextureUpdated(surface)
            if (!released) {
                markFirstFrameReady()
            }
        }
    }

    private fun computeVideoViewScale(scaleMode: Int): Int {
        return when (scaleMode) {
            1 -> VideoView.SCREEN_SCALE_DEFAULT
            2 -> VideoView.SCREEN_SCALE_CENTER_CROP
            else -> {
                val w = videoWidth
                val h = videoHeight
                if (w > 0 && h > 0 && w > h * 1.08f) {
                    VideoView.SCREEN_SCALE_DEFAULT
                } else if (w > 0 && h > 0 && h >= w * 1.2f) {
                    VideoView.SCREEN_SCALE_CENTER_CROP
                } else {
                    VideoView.SCREEN_SCALE_DEFAULT
                }
            }
        }
    }

    private fun syncDimensionsAndScale() {
        val size = videoView.videoSize
        if (size != null && size.size >= 2 && size[0] > 0 && size[1] > 0) {
            if (videoWidth != size[0] || videoHeight != size[1]) {
                videoWidth = size[0]
                videoHeight = size[1]
                videoView.setScreenScaleType(computeVideoViewScale(config.scaleMode))
            }
        }
    }

    fun warmUpPreload() {
        if (released || item.isImagePost || startedPrepared) return
        foregroundWanted = false
        videoView.setEnableAudioFocus(false)
        videoView.setMute(true)
        prepareCurrentCandidate(autoStart = false)
    }

    fun setForegroundActive(active: Boolean) {
        if (released || item.isImagePost) return
        val becomingActive = active && !foregroundWanted
        foregroundWanted = active
        mainHandler.removeCallbacks(progressRunnable)
        container.keepScreenOn = active && !pausedByUser

        if (active) {
            if (becomingActive) {
                foregroundActivatedAtMs = System.currentTimeMillis()
                videoRecoveryAttempted = false
            }
            videoView.setEnableAudioFocus(true)
            videoView.setMute(false)
            applyEffectiveSpeed()
            if (!startedPrepared || playState == VideoView.STATE_IDLE || playState == VideoView.STATE_ERROR) {
                errorMessage = ""
                prepareCurrentCandidate(autoStart = !pausedByUser)
            } else if (!pausedByUser) {
                videoView.resume()
                if (!videoView.isPlaying) {
                    videoView.start()
                }
                isPlaying = true
            }
            mainHandler.post(progressRunnable)
        } else {
            foregroundActivatedAtMs = 0L
            boostActive = false
            videoView.setMute(true)
            if (videoView.isPlaying || playState == VideoView.STATE_PLAYING || playState == VideoView.STATE_BUFFERED) {
                videoView.pause()
            }
            isPlaying = false
        }
    }

    private fun prepareCurrentCandidate(autoStart: Boolean) {
        if (released || candidates.isEmpty()) {
            errorMessage = "该作品无可用视频流地址"
            isBuffering = false
            return
        }
        val (url, hdrs) = candidates[candidateIndex.coerceIn(0, candidates.lastIndex)]
        startedPrepared = true
        errorMessage = ""
        if (!firstFrameReady) isBuffering = true
        val headerMap = HashMap(hdrs).takeIf { it.isNotEmpty() }

        if (videoView.currentPlayState != VideoView.STATE_IDLE) {
            videoView.setUrl(url, headerMap)
            videoView.replay(true)
        } else {
            videoView.setUrl(url, headerMap)
            videoView.start()
        }
        videoView.setScreenScaleType(computeVideoViewScale(config.scaleMode))
        videoView.setLooping(!config.autoPlayNext)
        if (!autoStart) {
            videoView.setMute(true)
        }
        mainHandler.removeCallbacks(stallFailoverRunnable)
        if (candidates.size > 1) {
            mainHandler.postDelayed(stallFailoverRunnable, 8_500L)
        }
    }

    fun toggleUserPause() {
        if (released || item.isImagePost) return
        pausedByUser = !pausedByUser
        container.keepScreenOn = foregroundWanted && !pausedByUser
        if (pausedByUser) {
            videoView.pause()
            isPlaying = false
        } else if (foregroundWanted) {
            if (playState == VideoView.STATE_ERROR || playState == VideoView.STATE_IDLE) {
                retryFromStart()
            } else {
                videoView.setMute(false)
                videoView.resume()
                if (!videoView.isPlaying) videoView.start()
                isPlaying = true
            }
        }
    }

    fun setLongPressBoost(enabled: Boolean) {
        if (released) return
        boostActive = enabled
        applyEffectiveSpeed()
    }

    fun setNormalSpeed(speed: Float) {
        if (released) return
        currentSpeed = speed.coerceIn(0.5f, 3.0f)
        applyEffectiveSpeed()
    }

    val effectiveSpeed: Float
        get() = if (boostActive) config.longPressSpeed else currentSpeed

    private fun applyEffectiveSpeed() {
        runCatching { videoView.setSpeed(effectiveSpeed) }
    }

    fun switchQuality(qualityId: String) {
        if (released || qualityId == activeQualityId) return
        val savedPos = positionMs
        activeQualityId = qualityId
        candidates = item.allCandidateUrls(qualityId, config.preferHevc)
        candidateIndex = 0
        firstFrameReady = false
        videoRecoveryAttempted = false
        if (savedPos > 500L) {
            videoView.skipPositionWhenPlay(savedPos.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
        }
        prepareCurrentCandidate(autoStart = foregroundWanted && !pausedByUser)
    }

    fun applyConfigUpdate(newConfig: ShortVideoPlayerConfig) {
        if (released) return
        val decoderChanged = newConfig.decoderMode != config.decoderMode
        config = newConfig
        videoView.setLooping(!newConfig.autoPlayNext)
        if (decoderChanged) {
            val savedPos = positionMs
            firstFrameReady = false
            videoView.release()
            applyDecoderConfiguration(newConfig)
            if (savedPos > 500L) {
                videoView.skipPositionWhenPlay(savedPos.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            }
            if (startedPrepared) {
                prepareCurrentCandidate(autoStart = foregroundWanted && !pausedByUser)
            }
        } else {
            videoView.setScreenScaleType(computeVideoViewScale(newConfig.scaleMode))
            applyEffectiveSpeed()
        }
    }

    fun seekTo(targetMs: Long) {
        if (released || item.isImagePost) return
        val clamped = targetMs.coerceIn(0L, durationMs.coerceAtLeast(targetMs))
        positionMs = clamped
        runCatching { videoView.seekTo(clamped) }
        if (pausedByUser && foregroundWanted) {
            pausedByUser = false
            videoView.setMute(false)
            videoView.resume()
            if (!videoView.isPlaying) videoView.start()
            isPlaying = true
        }
    }

    fun retryFromStart() {
        if (released) return
        candidateIndex = 0
        pausedByUser = false
        errorMessage = ""
        firstFrameReady = false
        videoRecoveryAttempted = false
        runCatching { videoView.release() }
        applyDecoderConfiguration(config)
        prepareCurrentCandidate(autoStart = foregroundWanted)
    }

    fun detachFromParent() {
        (container.parent as? ViewGroup)?.removeView(container)
    }

    fun release() {
        if (released) return
        released = true
        foregroundWanted = false
        onPlaybackCompleted = null
        onFirstFrameRendered = null
        mainHandler.removeCallbacks(progressRunnable)
        mainHandler.removeCallbacks(stallFailoverRunnable)
        container.keepScreenOn = false
        runCatching { videoView.release() }
        detachFromParent()
    }
}

/**
 * 2 槽位方向感知短视频播放池（严格对齐硬件解码器并发上限，杜绝麒麟等 SoC VDM 帧缓冲耗尽）：
 * - 任何时刻最多同时驻留 2 个硬件解码器（1 个当前前台播放 + 1 个沿滑动方向的下一条预热）
 * - 先淘汰释放旧解码器，等当前视频真实首帧出画 + 320ms 异步硬件回收完成后再启动下一条预热
 * - 页面组合阶段仅通过 peekSlot 只读获取，绝不在滑动拖拽中途额外分配第 3/4 个 MediaCodec
 */
class ShortVideoPlayerPool(private val context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val slots = mutableStateMapOf<String, ShortVideoSlotHolder>()

    private var lastActiveIndex = -1
    private var travelDirection = 1
    private var pendingPreloadRunnable: Runnable? = null

    private var bgmPlayer: MediaPlayer? = null
    private var bgmUrlLoaded: String = ""
    var bgmPausedByUser by mutableStateOf(false)
        private set

    /** 供 VerticalPager 页面只读观察，绝不在页面组合期间创建解码器 */
    fun peekSlot(uniqueKey: String): ShortVideoSlotHolder? =
        slots[uniqueKey]?.takeIf { !it.released }

    private fun getOrCreateSlot(
        item: ShortVideoItem,
        config: ShortVideoPlayerConfig,
    ): ShortVideoSlotHolder {
        val existing = slots[item.uniqueKey]
        if (existing != null && !existing.released) return existing
        val created = ShortVideoSlotHolder(
            appContext = appContext,
            item = item,
            initialConfig = config,
        )
        slots[item.uniqueKey] = created
        return created
    }

    fun syncWindow(
        items: List<ShortVideoItem>,
        activeIndex: Int,
        feedActive: Boolean,
        config: ShortVideoPlayerConfig,
        onActiveCompleted: (() -> Unit)? = null,
    ) {
        cancelPendingPreload()
        if (items.isEmpty() || activeIndex !in items.indices) {
            pauseAll()
            return
        }

        if (lastActiveIndex >= 0 && activeIndex != lastActiveIndex) {
            travelDirection = if (activeIndex > lastActiveIndex) 1 else -1
        }
        lastActiveIndex = activeIndex

        val activeItem = items[activeIndex]
        val isMpvMode = isMpvConfigured(config)
        val preloadIdx = if (config.preloadNeighbors && !isMpvMode) {
            val primary = activeIndex + travelDirection
            if (primary in items.indices) primary else (activeIndex - travelDirection).takeIf { it in items.indices }
        } else {
            null
        }

        // 1. 先立即释放所有不在 {activeIndex, preloadIdx(若已存在)} 中的旧解码器，确保并发硬件解码器先降下来
        val allowedExistingKeys = buildSet {
            add(activeItem.uniqueKey)
            if (preloadIdx != null) {
                val pKey = items[preloadIdx].uniqueKey
                if (slots.containsKey(pKey)) add(pKey)
            }
        }
        val toEvict = slots.keys.filter { it !in allowedExistingKeys }
        toEvict.forEach { key ->
            slots.remove(key)?.release()
        }

        // 2. 激活当前视频（若命中上一轮预热槽位则直接 0ms 无缝接管）
        if (activeItem.isImagePost) {
            slots.values.forEach { it.setForegroundActive(false) }
            syncBgmForImagePost(activeItem, feedActive)
            if (feedActive && preloadIdx != null) {
                scheduleNeighborPreload(items, activeIndex, preloadIdx, config, delayMs = 320L)
            }
        } else {
            stopBgm()
            // 确保若已有其它预留槽位，先暂停静音它；如果当前槽位尚未在池中且池已满 2 个，先腾出非当前槽位
            if (!slots.containsKey(activeItem.uniqueKey) && slots.size >= 2) {
                val extraKeys = slots.keys.toList()
                extraKeys.forEach { k -> slots.remove(k)?.release() }
            }
            slots.forEach { (k, holder) ->
                if (k != activeItem.uniqueKey) holder.setForegroundActive(false)
            }

            val activeSlot = getOrCreateSlot(activeItem, config)
            activeSlot.onPlaybackCompleted = onActiveCompleted

            if (feedActive && preloadIdx != null) {
                if (activeSlot.firstFrameReady) {
                    scheduleNeighborPreload(items, activeIndex, preloadIdx, config, delayMs = 320L)
                } else {
                    activeSlot.onFirstFrameRendered = {
                        scheduleNeighborPreload(items, activeIndex, preloadIdx, config, delayMs = 320L)
                    }
                }
            } else {
                activeSlot.onFirstFrameRendered = null
            }

            activeSlot.setForegroundActive(feedActive)
        }
    }

    private fun scheduleNeighborPreload(
        items: List<ShortVideoItem>,
        expectedActiveIndex: Int,
        neighborIndex: Int,
        config: ShortVideoPlayerConfig,
        delayMs: Long,
    ) {
        cancelPendingPreload()
        if (neighborIndex !in items.indices || isMpvConfigured(config) || !config.preloadNeighbors) return
        val neighborItem = items[neighborIndex]
        if (neighborItem.isImagePost) return

        val runnable = Runnable {
            pendingPreloadRunnable = null
            if (lastActiveIndex != expectedActiveIndex) return@Runnable
            val activeKey = items.getOrNull(expectedActiveIndex)?.uniqueKey ?: return@Runnable
            // 严控池内最多 2 个解码实例（active + neighbor）
            val staleKeys = slots.keys.filter { it != activeKey && it != neighborItem.uniqueKey }
            staleKeys.forEach { k -> slots.remove(k)?.release() }
            if (slots.size >= 2 && !slots.containsKey(neighborItem.uniqueKey)) return@Runnable

            val neighborSlot = getOrCreateSlot(neighborItem, config)
            neighborSlot.setForegroundActive(false)
            neighborSlot.warmUpPreload()
        }
        pendingPreloadRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelPendingPreload() {
        pendingPreloadRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingPreloadRunnable = null
    }

    private fun isMpvConfigured(cfg: ShortVideoPlayerConfig): Boolean =
        cfg.decoderMode == 4 && PlayerHelper.isMpvEnabled()

    fun applyConfigToAll(newConfig: ShortVideoPlayerConfig) {
        cancelPendingPreload()
        if (isMpvConfigured(newConfig) && slots.size > 1) {
            val activeKey = slots.entries.firstOrNull { it.value.isPlaying }?.key
            slots.keys.filter { it != activeKey }.forEach { k -> slots.remove(k)?.release() }
        }
        slots.values.forEach { it.applyConfigUpdate(newConfig) }
    }

    fun toggleBgmPause() {
        val mp = bgmPlayer ?: return
        bgmPausedByUser = !bgmPausedByUser
        runCatching {
            if (bgmPausedByUser) {
                if (mp.isPlaying) mp.pause()
            } else {
                mp.start()
            }
        }
    }

    private fun syncBgmForImagePost(item: ShortVideoItem, feedActive: Boolean) {
        val url = item.bgmUrl.trim()
        if (url.isEmpty() || !feedActive) {
            runCatching { bgmPlayer?.takeIf { it.isPlaying }?.pause() }
            return
        }
        if (bgmUrlLoaded == url && bgmPlayer != null) {
            if (!bgmPausedByUser) {
                runCatching { if (bgmPlayer?.isPlaying == false) bgmPlayer?.start() }
            }
            return
        }
        stopBgm()
        bgmPausedByUser = false
        bgmUrlLoaded = url
        runCatching {
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .build(),
            )
            mp.isLooping = true
            mp.setDataSource(appContext, Uri.parse(url), item.headers)
            mp.setOnPreparedListener { player ->
                if (!bgmPausedByUser) {
                    runCatching { player.start() }
                }
            }
            mp.prepareAsync()
            bgmPlayer = mp
        }
    }

    private fun stopBgm() {
        bgmUrlLoaded = ""
        bgmPausedByUser = false
        runCatching {
            bgmPlayer?.stop()
            bgmPlayer?.release()
        }
        bgmPlayer = null
    }

    fun pauseAll() {
        cancelPendingPreload()
        slots.values.forEach { it.setForegroundActive(false) }
        runCatching { bgmPlayer?.takeIf { it.isPlaying }?.pause() }
    }

    fun releaseAll() {
        cancelPendingPreload()
        val all = slots.values.toList()
        slots.clear()
        all.forEach { it.release() }
        stopBgm()
    }
}
