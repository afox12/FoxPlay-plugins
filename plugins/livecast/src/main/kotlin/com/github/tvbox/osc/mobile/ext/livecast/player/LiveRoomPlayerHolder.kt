package com.github.tvbox.osc.mobile.ext.livecast.player

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.github.tvbox.osc.mobile.ext.livecast.model.LiveDanmakuMessage
import com.github.tvbox.osc.mobile.ext.livecast.model.LivePlayerConfig
import com.github.tvbox.osc.player.MyVideoView
import com.github.tvbox.osc.player.danmu.DanmuStateListener
import com.github.tvbox.osc.player.danmu.FrameDanmakuView
import com.github.tvbox.osc.player.danmu.FrameDanmuController
import com.github.tvbox.osc.util.DanmuHelper
import com.github.tvbox.osc.util.HawkConfig
import com.github.tvbox.osc.util.PlayerHelper
import com.orhanobut.hawk.Hawk
import org.json.JSONObject
import xyz.doikki.videoplayer.player.VideoView
import kotlin.math.roundToInt

val LiveCastScaleOptions = listOf(
    0 to "适应屏幕",
    1 to "16:9",
    2 to "4:3",
    3 to "拉伸铺满",
    4 to "原始比例",
    5 to "居中裁剪",
)

data class DecoderChoice(val mode: Int, val label: String)

fun availableDecoderChoices(): List<DecoderChoice> = buildList {
    add(DecoderChoice(0, "跟随默认"))
    add(DecoderChoice(1, "EXO (Media3)"))
    if (PlayerHelper.isIjkEnabled()) {
        add(DecoderChoice(2, "IJK 硬解"))
        add(DecoderChoice(3, "IJK 软解"))
    }
    if (PlayerHelper.isMpvEnabled()) {
        add(DecoderChoice(4, "MPV 内核"))
    }
}

/**
 * 直播间多内核视频 + 逐帧实时弹幕一体化宿主：
 * - 封装宿主 MyVideoView（支持 Media3 / IJK 硬软解 / MPV）与 FrameDanmakuView 逐帧弹幕引擎
 * - 默认采用 `scaleMode = 0`（等比最大化贴边适应屏幕，不拉伸不变形）
 * - 支持卡顿/断流超时自愈回调（自动切备用 CDN 线路或重刷签名流）
 */
class LiveRoomPlayerHolder(private val appContext: Context) {
    val container = FrameLayout(appContext)
    val videoView = MyVideoView(appContext)
    val danmakuView = FrameDanmakuView(appContext)
    private val danmuController: FrameDanmuController
    private val mainHandler = Handler(Looper.getMainLooper())

    var playState by mutableIntStateOf(VideoView.STATE_IDLE)
        private set
    var isPlaying by mutableStateOf(false)
        private set
    var tcpSpeedBytes by mutableLongStateOf(0L)
        private set
    var videoResolution by mutableStateOf("")
        private set
    var videoAspect by mutableFloatStateOf(16f / 9f)
        private set
    var isMuted by mutableStateOf(false)
        private set

    var onStallOrError: ((alreadyStarted: Boolean) -> Unit)? = null
    var onFirstFrameRendered: (() -> Unit)? = null

    private var currentUrl: String = ""
    private var currentHeaders: Map<String, String> = emptyMap()
    private var currentConfig: LivePlayerConfig = LivePlayerConfig()
    private var appliedDecoderMode: Int = -1
    private var startedOnce = false
    private var released = false

    private val stallRunnable = Runnable {
        if (!released) {
            onStallOrError?.invoke(startedOnce)
        }
    }

    private val statsTicker = object : Runnable {
        override fun run() {
            if (released) return
            tcpSpeedBytes = videoView.tcpSpeed.coerceAtLeast(0L)
            syncVideoDimensions()
            mainHandler.postDelayed(this, 1_000L)
        }
    }

    init {
        container.setBackgroundColor(Color.BLACK)
        container.keepScreenOn = true
        container.addView(
            videoView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
                Gravity.CENTER,
            ),
        )
        container.addView(
            danmakuView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ),
        )

        videoView.setProgressManager(null)
        danmuController = FrameDanmuController(
            videoView,
            DanmuStateListener { /* no-op */ },
            danmakuView,
        )

        applyPlayerConfig(currentConfig, forceReinitDecoder = true)
        prepareLiveDanmakuLayer()

        videoView.addOnStateChangeListener(
            object : VideoView.OnStateChangeListener {
                override fun onPlayerStateChanged(playerState: Int) = Unit

                override fun onPlayStateChanged(state: Int) {
                    playState = state
                    val nowPlaying = state == VideoView.STATE_PLAYING ||
                        (state == VideoView.STATE_BUFFERED && videoView.isPlaying)
                    isPlaying = nowPlaying
                    container.keepScreenOn = nowPlaying || state == VideoView.STATE_PREPARING || state == VideoView.STATE_BUFFERING
                    mainHandler.removeCallbacks(stallRunnable)

                    when (state) {
                        VideoView.STATE_PREPARED -> syncVideoDimensions()
                        VideoView.STATE_PLAYING, VideoView.STATE_BUFFERED -> {
                            syncVideoDimensions()
                            startedOnce = true
                            onFirstFrameRendered?.invoke()
                        }
                        VideoView.STATE_ERROR, VideoView.STATE_PLAYBACK_COMPLETED -> {
                            if (currentConfig.autoSwitchLineOnStall) {
                                mainHandler.postDelayed(stallRunnable, 2_800L)
                            }
                        }
                        VideoView.STATE_PREPARING, VideoView.STATE_BUFFERING -> {
                            if (currentConfig.autoSwitchLineOnStall) {
                                val timeoutMs = (currentConfig.stallTimeoutSec * 1_000L).coerceIn(5_000L, 30_000L)
                                mainHandler.postDelayed(stallRunnable, timeoutMs)
                            }
                        }
                    }
                }
            },
        )
        mainHandler.post(statsTicker)
    }

    private fun prepareLiveDanmakuLayer() {
        val globalWasOpen = DanmuHelper.isOpen()
        if (!globalWasOpen) {
            DanmuHelper.setOpen(true)
        }
        danmuController.check("ws://foxplay-livecast", "live", "live")
        syncDanmakuConfig()
    }

    fun applyPlayerConfig(config: LivePlayerConfig, forceReinitDecoder: Boolean = false) {
        if (released) return
        val decoderChanged = forceReinitDecoder || config.decoderMode != appliedDecoderMode
        val scaleChanged = config.scaleMode != currentConfig.scaleMode
        currentConfig = config

        if (decoderChanged) {
            val wasUrl = currentUrl
            val wasHeaders = currentHeaders
            if (videoView.currentPlayState != VideoView.STATE_IDLE) {
                videoView.release()
            }
            val cfgJson = buildPlayerConfigJson(config)
            PlayerHelper.updateCfg(videoView, cfgJson)
            appliedDecoderMode = config.decoderMode
            if (wasUrl.isNotBlank()) {
                playStream(wasUrl, wasHeaders)
            }
        } else if (scaleChanged) {
            videoView.setScreenScaleType(config.scaleMode)
        }

        syncDanmakuConfig()
    }

    private fun buildPlayerConfigJson(config: LivePlayerConfig): JSONObject {
        val defaultPl = Hawk.get(HawkConfig.LIVE_PLAY_TYPE, Hawk.get(HawkConfig.PLAY_TYPE, PlayerHelper.PLAY_TYPE_EXO))
            .let { if (it == 0) PlayerHelper.PLAY_TYPE_EXO else it }
        val renderType = Hawk.get(HawkConfig.PLAY_RENDER, 1)
        val (pl, ijkMode) = when (config.decoderMode) {
            1 -> PlayerHelper.PLAY_TYPE_EXO to "硬解码"
            2 -> PlayerHelper.PLAY_TYPE_IJK to "硬解码"
            3 -> PlayerHelper.PLAY_TYPE_IJK to "软解码"
            4 -> PlayerHelper.PLAY_TYPE_MPV to "硬解码"
            else -> defaultPl to Hawk.get(HawkConfig.IJK_CODEC, "硬解码")
        }
        return JSONObject()
            .put("pl", pl)
            .put("ijk", ijkMode)
            .put("pr", renderType)
            .put("sc", config.scaleMode)
    }

    private fun syncDanmakuConfig() {
        danmakuView.setSuppressed(!currentConfig.danmakuEnabled)
        if (currentConfig.danmakuEnabled) {
            val maxLines = (12 * currentConfig.danmakuAreaFraction).roundToInt().coerceIn(3, 14)
            danmuController.applyLiveSettings(
                maxLines,
                currentConfig.danmakuSpeed,
                currentConfig.danmakuAlpha,
                currentConfig.danmakuScale,
                DanmuHelper.getStroke(),
                12,
            )
        }
    }

    fun playStream(url: String, headers: Map<String, String>) {
        if (released || url.isBlank()) return
        currentUrl = url
        currentHeaders = headers
        startedOnce = false
        videoResolution = ""
        mainHandler.removeCallbacks(stallRunnable)

        val headerMap = HashMap(headers).takeIf { it.isNotEmpty() }
        if (videoView.currentPlayState != VideoView.STATE_IDLE) {
            videoView.setUrl(url, headerMap)
            videoView.replay(true)
        } else {
            videoView.setUrl(url, headerMap)
            videoView.start()
        }
        videoView.setScreenScaleType(currentConfig.scaleMode)
        if (isMuted) {
            videoView.setMute(true)
        }
    }

    fun pushDanmaku(msg: LiveDanmakuMessage) {
        if (released || !currentConfig.danmakuEnabled || msg.isSystem) return
        if (!DanmuHelper.isOpen()) {
            DanmuHelper.setOpen(true)
            danmuController.check("ws://foxplay-livecast", "live", "live")
            syncDanmakuConfig()
        }
        danmuController.addLiveDanmaku(msg.text, msg.mode, msg.color, 25f)
    }

    fun clearDanmakuScreen() {
        if (released) return
        danmuController.check("ws://foxplay-livecast", "live", "live")
        syncDanmakuConfig()
    }

    fun togglePlayPause() {
        if (released) return
        if (videoView.isPlaying) {
            videoView.pause()
            isPlaying = false
        } else if (currentUrl.isNotBlank()) {
            if (videoView.currentPlayState == VideoView.STATE_IDLE || videoView.currentPlayState == VideoView.STATE_ERROR) {
                playStream(currentUrl, currentHeaders)
            } else {
                videoView.start()
            }
        }
    }

    fun pause() {
        if (!released && videoView.isPlaying) {
            videoView.pause()
            isPlaying = false
        }
    }

    fun resume() {
        if (!released && !videoView.isPlaying && currentUrl.isNotBlank()) {
            if (videoView.currentPlayState == VideoView.STATE_IDLE) {
                playStream(currentUrl, currentHeaders)
            } else {
                videoView.start()
            }
        }
    }

    fun toggleMute() {
        if (released) return
        isMuted = !isMuted
        videoView.setMute(isMuted)
    }

    fun reloadCurrentStream() {
        if (currentUrl.isNotBlank()) {
            playStream(currentUrl, currentHeaders)
        }
    }

    private fun syncVideoDimensions() {
        val size = videoView.videoSize
        if (size != null && size.size >= 2 && size[0] > 0 && size[1] > 0) {
            videoResolution = "${size[0]}×${size[1]}"
            videoAspect = size[0].toFloat() / size[1].toFloat()
        }
    }

    fun release() {
        if (released) return
        released = true
        mainHandler.removeCallbacks(stallRunnable)
        mainHandler.removeCallbacks(statsTicker)
        container.keepScreenOn = false
        runCatching { danmuController.destroy() }
        runCatching { videoView.release() }
    }
}
