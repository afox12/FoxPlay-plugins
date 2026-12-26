package com.github.tvbox.osc.mobile.ext.music.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.util.Log
import android.widget.Toast
import com.github.tvbox.osc.mobile.ext.music.model.AudioQuality
import com.github.tvbox.osc.mobile.ext.music.model.LrcParser
import com.github.tvbox.osc.mobile.ext.music.model.LyricLine
import com.github.tvbox.osc.mobile.ext.music.model.MusicTrack
import com.github.tvbox.osc.mobile.ext.music.model.PlayRepeatMode
import com.github.tvbox.osc.mobile.ext.music.model.ResolvedAudioStream
import com.github.tvbox.osc.mobile.ext.music.source.MusicSourceCoordinator
import com.github.tvbox.osc.mobile.ext.music.store.MusicStore
import com.github.tvbox.osc.mobile.ext.music.ui.player.DesktopLyricOverlayManager
import com.github.tvbox.osc.mobile.extension.ExtensionAudioBridge
import com.github.tvbox.osc.mobile.extension.ExtensionAudioSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.random.Random

data class MusicPlaybackState(
    val queue: List<MusicTrack> = emptyList(),
    val currentIndex: Int = -1,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val activeStream: ResolvedAudioStream? = null,
    val lyrics: List<LyricLine> = emptyList(),
    val lyricsTrackKey: String = "",
    val activeLyricIndex: Int = -1,
    val lyricLoading: Boolean = false,
    val errorMessage: String? = null,
    val fullPlayerVisible: Boolean = false,
    val miniBarDismissed: Boolean = false,
    val lyricSettingsSheetRequested: Boolean = false,
) {
    val currentTrack: MusicTrack? get() = queue.getOrNull(currentIndex)
    val activeLyricText: String?
        get() = (lyrics.getOrNull(activeLyricIndex) ?: lyrics.firstOrNull())
            ?.text?.takeIf { it.isNotBlank() }
}

object MusicPlayerController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(MusicPlaybackState())
    val state: StateFlow<MusicPlaybackState> = _state.asStateFlow()

    @Volatile private var appContext: Context? = null
    private var mediaPlayer: MediaPlayer? = null
    private var playJob: Job? = null
    private var lyricJob: Job? = null
    private var tickerJob: Job? = null
    private var focusRequest: AudioFocusRequest? = null
    private var resumeAfterTransientLoss = false

    private val audioAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        scope.launch {
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> {
                    resumeAfterTransientLoss = false
                    pause()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    if (_state.value.playing) {
                        resumeAfterTransientLoss = true
                        pause(keepFocus = true)
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    runCatching { mediaPlayer?.setVolume(0.25f, 0.25f) }
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    runCatching { mediaPlayer?.setVolume(1.0f, 1.0f) }
                    if (resumeAfterTransientLoss) {
                        resumeAfterTransientLoss = false
                        resume()
                    }
                }
            }
        }
    }

    private val systemAudioSession = object : ExtensionAudioSession {
        override val owner: Any get() = this@MusicPlayerController
        override val title: String get() = _state.value.currentTrack?.title.orEmpty()
        override val subtitle: String get() = _state.value.currentTrack?.artist.orEmpty()
        override val coverUrl: String get() = _state.value.currentTrack?.coverUrl.orEmpty()
        override val activeLyric: String get() = _state.value.activeLyricText.orEmpty()
        override val statusBarLyricEnabled: Boolean get() = MusicStore.prefs.value.statusBarLyricEnabled
        override val showFavoriteAction: Boolean get() = MusicStore.prefs.value.notificationFavoriteEnabled
        override val isFavorite: Boolean
            get() = _state.value.currentTrack?.let(MusicStore::isFavorite) == true
        override val desktopLyricEnabled: Boolean get() = MusicStore.prefs.value.desktopLyricEnabled
        override val desktopLyricLocked: Boolean get() = MusicStore.prefs.value.desktopLyricLocked
        override val playing: Boolean get() = _state.value.playing
        override val duration: Long get() = _state.value.durationMs
        override val position: Long get() = _state.value.positionMs

        override fun play() { scope.launch { resume() } }
        override fun pause() { scope.launch { this@MusicPlayerController.pause() } }
        override fun seekTo(positionMs: Long) { scope.launch { this@MusicPlayerController.seekTo(positionMs) } }
        override fun skipToPrevious() { scope.launch { skipPrevious() } }
        override fun skipToNext() { scope.launch { skipNext(fromAutoComplete = false) } }
        override fun toggleFavorite() {
            scope.launch {
                _state.value.currentTrack?.let { track ->
                    MusicStore.toggleFavorite(track)
                    syncSystemSession()
                }
            }
        }
        override fun toggleDesktopLyric() {
            scope.launch {
                val ctx = appContext ?: return@launch
                val p = MusicStore.prefs.value
                if (!p.desktopLyricEnabled && !DesktopLyricOverlayManager.canDrawOverlays(ctx)) {
                    DesktopLyricOverlayManager.requestOverlayPermission(ctx)
                } else {
                    val next = !p.desktopLyricEnabled
                    MusicStore.updatePrefs { it.copy(desktopLyricEnabled = next) }
                    Toast.makeText(ctx, if (next) "桌面歌词已开启" else "桌面歌词已关闭", Toast.LENGTH_SHORT).show()
                }
                syncSystemSession()
            }
        }
        override fun toggleDesktopLyricLock() {
            scope.launch {
                val ctx = appContext ?: return@launch
                val p = MusicStore.prefs.value
                if (!p.desktopLyricEnabled) {
                    if (!DesktopLyricOverlayManager.canDrawOverlays(ctx)) {
                        DesktopLyricOverlayManager.requestOverlayPermission(ctx)
                    } else {
                        MusicStore.updatePrefs { it.copy(desktopLyricEnabled = true, desktopLyricLocked = false) }
                        Toast.makeText(ctx, "已开启桌面悬浮歌词", Toast.LENGTH_SHORT).show()
                    }
                } else if (p.desktopLyricLocked) {
                    MusicStore.updatePrefs { it.copy(desktopLyricLocked = false) }
                    Toast.makeText(ctx, "桌面歌词已解锁", Toast.LENGTH_SHORT).show()
                } else {
                    MusicStore.updatePrefs { it.copy(desktopLyricLocked = true) }
                    Toast.makeText(ctx, "桌面歌词已锁定（点击穿透）", Toast.LENGTH_SHORT).show()
                }
                syncSystemSession()
            }
        }
        override fun toggleStatusBarLyric() {
            scope.launch {
                val ctx = appContext ?: return@launch
                val p = MusicStore.prefs.value
                if (!p.statusBarLyricEnabled && !DesktopLyricOverlayManager.canDrawOverlays(ctx)) {
                    DesktopLyricOverlayManager.requestOverlayPermission(ctx)
                }
                val next = !p.statusBarLyricEnabled
                MusicStore.updatePrefs { it.copy(statusBarLyricEnabled = next, statusBarTopOverlay = true) }
                Toast.makeText(ctx, if (next) "顶部状态栏歌词已开启" else "状态栏歌词已关闭", Toast.LENGTH_SHORT).show()
                syncSystemSession()
            }
        }
        override fun openLyricSettings() {
            scope.launch {
                _state.update {
                    it.copy(
                        miniBarDismissed = false,
                        fullPlayerVisible = true,
                        lyricSettingsSheetRequested = true,
                    )
                }
            }
        }
        override fun onStopFromSystem() { scope.launch { stopAndClose() } }
    }

    fun init(context: Context) {
        if (appContext != null) return
        val app = context.applicationContext
        appContext = app
        MusicStore.init(app)
        val snap = MusicStore.loadQueueSnapshot()
        if (snap.tracks.isNotEmpty() && snap.currentIndex in snap.tracks.indices) {
            _state.update {
                it.copy(
                    queue = snap.tracks,
                    currentIndex = snap.currentIndex,
                    durationMs = snap.tracks[snap.currentIndex].durationMs,
                    miniBarDismissed = snap.miniBarDismissed,
                )
            }
            // 未播放状态下也立即预拉取当前曲目歌词（LRC + KRC/YRC 逐字 + 翻译）
            fetchLyricsForCurrent(resetExisting = false)
        }
        scope.launch {
            MusicStore.prefs.collect { prefs ->
                DesktopLyricOverlayManager.sync(app, _state.value, prefs)
                if (_state.value.currentTrack != null && mediaPlayer != null) {
                    syncSystemSession()
                }
            }
        }
        scope.launch {
            MusicStore.favorites.collect {
                if (_state.value.currentTrack != null && mediaPlayer != null) {
                    syncSystemSession()
                }
            }
        }
    }

    fun consumeLyricSettingsRequest() {
        _state.update { it.copy(lyricSettingsSheetRequested = false) }
    }

    fun setFullPlayerVisible(visible: Boolean) {
        _state.update { it.copy(fullPlayerVisible = visible) }
        if (visible && _state.value.currentTrack != null && _state.value.lyrics.isEmpty() && !_state.value.lyricLoading) {
            fetchLyricsForCurrent(resetExisting = false)
        }
        appContext?.let { DesktopLyricOverlayManager.sync(it, _state.value, MusicStore.prefs.value) }
    }

    /** 宿主进入视频详情、直播或短剧页时自动暂停音乐 */
    fun onHostMediaActiveChanged(active: Boolean) {
        if (active) {
            resumeAfterTransientLoss = false
            if (_state.value.playing) pause()
            if (_state.value.fullPlayerVisible) setFullPlayerVisible(false)
        }
        appContext?.let { DesktopLyricOverlayManager.onHostMediaActiveChanged(it, active) }
    }

    fun playQueue(context: Context, tracks: List<MusicTrack>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        init(context)
        val idx = startIndex.coerceIn(0, tracks.lastIndex)
        _state.update {
            it.copy(
                queue = tracks,
                currentIndex = idx,
                errorMessage = null,
                miniBarDismissed = false,
            )
        }
        MusicStore.saveQueueSnapshot(tracks, idx, miniBarDismissed = false)
        loadAndStartCurrent(resumePositionMs = 0L, forcedSourceId = null)
    }

    fun playSingle(context: Context, track: MusicTrack, openFullPlayer: Boolean = false) {
        init(context)
        val currentQueue = _state.value.queue.toMutableList()
        val existingIdx = currentQueue.indexOfFirst { it.uniqueKey == track.uniqueKey }
        val targetIdx = if (existingIdx >= 0) {
            currentQueue[existingIdx] = track
            existingIdx
        } else {
            val insertAt = (_state.value.currentIndex + 1).coerceIn(0, currentQueue.size)
            currentQueue.add(insertAt, track)
            insertAt
        }
        _state.update {
            it.copy(
                queue = currentQueue,
                currentIndex = targetIdx,
                errorMessage = null,
                fullPlayerVisible = if (openFullPlayer) true else it.fullPlayerVisible,
                miniBarDismissed = false,
            )
        }
        MusicStore.saveQueueSnapshot(currentQueue, targetIdx, miniBarDismissed = false)
        loadAndStartCurrent(resumePositionMs = 0L, forcedSourceId = null)
    }

    fun playAt(index: Int) {
        val q = _state.value.queue
        if (index !in q.indices) return
        _state.update { it.copy(currentIndex = index, errorMessage = null, miniBarDismissed = false) }
        MusicStore.saveQueueSnapshot(q, index, miniBarDismissed = false)
        loadAndStartCurrent(resumePositionMs = 0L, forcedSourceId = null)
    }

    fun togglePlay() {
        val s = _state.value
        if (s.playing) {
            pause()
        } else if (mediaPlayer != null && s.activeStream != null && s.errorMessage == null) {
            resume()
        } else if (s.currentTrack != null) {
            loadAndStartCurrent(resumePositionMs = s.positionMs, forcedSourceId = null)
        }
    }

    fun resume() {
        val mp = mediaPlayer
        if (mp == null || _state.value.activeStream == null) {
            if (_state.value.currentTrack != null) {
                loadAndStartCurrent(resumePositionMs = _state.value.positionMs, forcedSourceId = null)
            }
            return
        }
        requestAudioFocus()
        runCatching {
            mp.setVolume(1.0f, 1.0f)
            mp.start()
            _state.update { it.copy(playing = true, errorMessage = null, miniBarDismissed = false) }
            MusicStore.saveQueueSnapshot(_state.value.queue, _state.value.currentIndex, miniBarDismissed = false)
            startTicker()
            syncSystemSession()
        }
    }

    fun pause(keepFocus: Boolean = false) {
        if (!keepFocus) resumeAfterTransientLoss = false
        runCatching {
            if (mediaPlayer?.isPlaying == true) mediaPlayer?.pause()
        }
        _state.update { it.copy(playing = false) }
        stopTicker()
        if (!keepFocus) abandonAudioFocus()
        syncSystemSession()
    }

    fun seekTo(positionMs: Long) {
        val duration = _state.value.durationMs
        val clamped = if (duration > 0) positionMs.coerceIn(0L, duration) else positionMs.coerceAtLeast(0L)
        val mp = mediaPlayer
        if (mp == null) {
            _state.update {
                it.copy(
                    positionMs = clamped,
                    activeLyricIndex = LrcParser.activeLineIndex(it.lyrics, clamped),
                )
            }
            appContext?.let { DesktopLyricOverlayManager.sync(it, _state.value, MusicStore.prefs.value) }
            return
        }
        runCatching {
            mp.seekTo(clamped.toInt())
            _state.update {
                it.copy(
                    positionMs = clamped,
                    activeLyricIndex = LrcParser.activeLineIndex(it.lyrics, clamped),
                )
            }
            syncSystemSession()
        }
    }

    fun skipNext(fromAutoComplete: Boolean = false) {
        val s = _state.value
        val q = s.queue
        if (q.isEmpty()) return
        val mode = MusicStore.prefs.value.repeatMode
        if (fromAutoComplete && mode == PlayRepeatMode.LOOP_ONE) {
            seekTo(0L)
            resume()
            return
        }
        val nextIdx = when (mode) {
            PlayRepeatMode.SHUFFLE -> if (q.size <= 1) 0 else Random.nextInt(q.size)
            PlayRepeatMode.SEQUENCE -> {
                if (s.currentIndex + 1 > q.lastIndex) {
                    if (fromAutoComplete) {
                        pause()
                        seekTo(0L)
                        return
                    }
                    0
                } else s.currentIndex + 1
            }
            PlayRepeatMode.LOOP_ALL, PlayRepeatMode.LOOP_ONE -> (s.currentIndex + 1) % q.size
        }
        playAt(nextIdx)
    }

    fun skipPrevious() {
        val s = _state.value
        val q = s.queue
        if (q.isEmpty()) return
        if (s.positionMs > 4_000L && mediaPlayer != null) {
            seekTo(0L)
            return
        }
        val prevIdx = if (s.currentIndex - 1 < 0) q.lastIndex else s.currentIndex - 1
        playAt(prevIdx)
    }

    fun switchSource(sourceId: String) {
        if (_state.value.currentTrack == null) return
        val pos = _state.value.positionMs
        loadAndStartCurrent(resumePositionMs = pos, forcedSourceId = sourceId)
    }

    fun switchQuality(quality: AudioQuality) {
        MusicStore.updatePrefs { it.copy(preferredQuality = quality) }
        if (_state.value.currentTrack == null) return
        val pos = _state.value.positionMs
        val currentResolvedSource = _state.value.activeStream?.resolvedBySourceId
        loadAndStartCurrent(resumePositionMs = pos, forcedSourceId = currentResolvedSource)
    }

    fun removeFromQueue(index: Int) {
        val s = _state.value
        if (index !in s.queue.indices) return
        val nextQueue = s.queue.toMutableList().also { it.removeAt(index) }
        if (nextQueue.isEmpty()) {
            stopAndClose()
            MusicStore.saveQueueSnapshot(emptyList(), -1)
            return
        }
        when {
            index < s.currentIndex -> {
                val newIdx = s.currentIndex - 1
                _state.update { it.copy(queue = nextQueue, currentIndex = newIdx) }
                MusicStore.saveQueueSnapshot(nextQueue, newIdx)
            }
            index == s.currentIndex -> {
                val newIdx = index.coerceAtMost(nextQueue.lastIndex)
                _state.update { it.copy(queue = nextQueue, currentIndex = newIdx) }
                MusicStore.saveQueueSnapshot(nextQueue, newIdx)
                loadAndStartCurrent(resumePositionMs = 0L, forcedSourceId = null)
            }
            else -> {
                _state.update { it.copy(queue = nextQueue) }
                MusicStore.saveQueueSnapshot(nextQueue, s.currentIndex)
            }
        }
    }

    /** 关闭底部迷你播放状态条（停止当前音频与通知，保留队列记录；下次点播任意歌曲时自动重新弹出） */
    fun dismissMiniBar() {
        playJob?.cancel()
        lyricJob?.cancel()
        stopTicker()
        releaseMediaPlayer()
        abandonAudioFocus()
        appContext?.let { ExtensionAudioBridge.host?.clearSession(it, this) }
        val s = _state.value
        _state.update {
            it.copy(
                playing = false,
                buffering = false,
                lyricLoading = false,
                fullPlayerVisible = false,
                miniBarDismissed = true,
                errorMessage = null,
            )
        }
        MusicStore.saveQueueSnapshot(s.queue, s.currentIndex, miniBarDismissed = true)
        appContext?.let { DesktopLyricOverlayManager.sync(it, _state.value, MusicStore.prefs.value) }
    }

    fun stopAndClose() {
        playJob?.cancel()
        lyricJob?.cancel()
        stopTicker()
        releaseMediaPlayer()
        abandonAudioFocus()
        appContext?.let { ExtensionAudioBridge.host?.clearSession(it, this) }
        _state.update {
            MusicPlaybackState()
        }
        appContext?.let { DesktopLyricOverlayManager.sync(it, _state.value, MusicStore.prefs.value) }
    }

    private fun loadAndStartCurrent(resumePositionMs: Long, forcedSourceId: String?) {
        val ctx = appContext ?: return
        val track = _state.value.currentTrack ?: return
        playJob?.cancel()
        stopTicker()
        releaseMediaPlayer()

        val cur = _state.value
        val hasSameTrackLyrics = cur.lyricsTrackKey == track.uniqueKey &&
            (cur.lyrics.isNotEmpty() || cur.lyricLoading)
        if (!hasSameTrackLyrics) {
            lyricJob?.cancel()
        }
        val resetLyrics = !hasSameTrackLyrics && forcedSourceId == null

        _state.update {
            it.copy(
                playing = false,
                buffering = true,
                positionMs = resumePositionMs,
                durationMs = track.durationMs,
                activeStream = if (forcedSourceId != null) it.activeStream else null,
                lyrics = if (resetLyrics) emptyList() else it.lyrics,
                lyricsTrackKey = if (resetLyrics) "" else it.lyricsTrackKey,
                activeLyricIndex = if (resetLyrics) -1 else LrcParser.activeLineIndex(it.lyrics, resumePositionMs),
                errorMessage = null,
                miniBarDismissed = false,
            )
        }
        MusicStore.recordHistory(track)
        MusicStore.bumpFavoriteToTopIfPresent(track)

        if (!hasSameTrackLyrics) {
            fetchLyricsForCurrent(resetExisting = resetLyrics)
        }

        playJob = scope.launch {
            val quality = MusicStore.prefs.value.preferredQuality
            val stream = runCatching {
                MusicSourceCoordinator.resolvePlayableStream(
                    context = ctx,
                    track = track,
                    quality = quality,
                    forcedSourceId = forcedSourceId,
                )
            }.getOrNull()

            if (stream == null || stream.url.isBlank()) {
                _state.update {
                    it.copy(
                        buffering = false,
                        playing = false,
                        errorMessage = if (forcedSourceId != null) "该音源未能解析此曲目，请尝试其它音源"
                        else "无法获取播放地址（可能受版权/VIP限制，请登录账号或导入自定义音源）",
                    )
                }
                return@launch
            }

            try {
                requestAudioFocus()
                val mp = MediaPlayer()
                mediaPlayer = mp
                mp.setAudioAttributes(audioAttributes)
                if (stream.headers.isEmpty()) {
                    mp.setDataSource(ctx, Uri.parse(stream.url))
                } else {
                    mp.setDataSource(ctx, Uri.parse(stream.url), stream.headers)
                }
                mp.setOnPreparedListener { player ->
                    if (mediaPlayer !== player) return@setOnPreparedListener
                    val realDuration = player.duration.toLong().takeIf { it > 0 } ?: track.durationMs
                    if (resumePositionMs in 1 until realDuration) {
                        runCatching { player.seekTo(resumePositionMs.toInt()) }
                    }
                    player.start()
                    _state.update {
                        it.copy(
                            playing = true,
                            buffering = false,
                            durationMs = realDuration,
                            activeStream = stream,
                            errorMessage = null,
                        )
                    }
                    startTicker()
                    syncSystemSession()
                }
                mp.setOnCompletionListener { player ->
                    if (mediaPlayer !== player) return@setOnCompletionListener
                    skipNext(fromAutoComplete = true)
                }
                mp.setOnErrorListener { player, what, extra ->
                    if (mediaPlayer !== player) return@setOnErrorListener true
                    Log.e("KoreplayMusic", "MediaPlayer error what=$what extra=$extra source=${stream.resolvedBySourceName}")
                    stopTicker()
                    _state.update {
                        it.copy(
                            playing = false,
                            buffering = false,
                            errorMessage = "音频解码或网络流中断 ($what/$extra)，可点击「换源」重试",
                        )
                    }
                    syncSystemSession()
                    true
                }
                mp.prepareAsync()
            } catch (e: Throwable) {
                Log.e("KoreplayMusic", "MediaPlayer start failed", e)
                releaseMediaPlayer()
                _state.update {
                    it.copy(
                        playing = false,
                        buffering = false,
                        errorMessage = "启动播放失败：${e.message ?: "无效音频流"}",
                    )
                }
            }
        }
    }

    private fun fetchLyricsForCurrent(resetExisting: Boolean) {
        val ctx = appContext ?: return
        val track = _state.value.currentTrack ?: return
        val targetKey = track.uniqueKey
        val cur = _state.value
        if (!resetExisting && cur.lyricsTrackKey == targetKey && (cur.lyrics.isNotEmpty() || cur.lyricLoading)) {
            return
        }
        lyricJob?.cancel()
        _state.update {
            it.copy(
                lyrics = if (resetExisting) emptyList() else it.lyrics,
                lyricsTrackKey = targetKey,
                activeLyricIndex = if (resetExisting) -1 else it.activeLyricIndex,
                lyricLoading = true,
            )
        }
        lyricJob = scope.launch {
            val lyricRes = runCatching { MusicSourceCoordinator.fetchLyric(ctx, track) }.getOrNull()
            val parsed = if (lyricRes != null) {
                LrcParser.parse(
                    rawLrc = lyricRes.rawLrc,
                    translatedLrc = lyricRes.translatedLrc,
                    wordByWordRaw = lyricRes.wordByWordRaw,
                )
            } else emptyList()
            if (_state.value.currentTrack?.uniqueKey == targetKey) {
                _state.update {
                    it.copy(
                        lyrics = parsed,
                        lyricsTrackKey = targetKey,
                        activeLyricIndex = LrcParser.activeLineIndex(parsed, it.positionMs),
                        lyricLoading = false,
                    )
                }
                DesktopLyricOverlayManager.sync(ctx, _state.value, MusicStore.prefs.value)
                if (mediaPlayer != null && !_state.value.miniBarDismissed) {
                    syncSystemSession()
                }
            }
        }
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive) {
                val mp = mediaPlayer
                if (mp != null && _state.value.playing) {
                    val pos = runCatching { mp.currentPosition.toLong().coerceAtLeast(0L) }.getOrDefault(_state.value.positionMs)
                    val dur = runCatching { mp.duration.toLong().takeIf { it > 0 } }.getOrNull() ?: _state.value.durationMs
                    val prevLyricIdx = _state.value.activeLyricIndex
                    val nextLyricIdx = LrcParser.activeLineIndex(_state.value.lyrics, pos)
                    _state.update { current ->
                        current.copy(
                            positionMs = pos,
                            durationMs = dur,
                            activeLyricIndex = nextLyricIdx,
                        )
                    }
                    appContext?.let { DesktopLyricOverlayManager.sync(it, _state.value, MusicStore.prefs.value) }
                    if (nextLyricIdx != prevLyricIdx) {
                        syncSystemSession()
                    }
                }
                delay(90L)
            }
        }
    }

    private fun stopTicker() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun releaseMediaPlayer() {
        val old = mediaPlayer
        mediaPlayer = null
        if (old != null) {
            runCatching { old.reset() }
            runCatching { old.release() }
        }
    }

    private fun requestAudioFocus() {
        val ctx = appContext ?: return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(audioAttributes)
                .setOnAudioFocusChangeListener(focusChangeListener)
                .build()
                .also { focusRequest = it }
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(focusChangeListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
    }

    private fun abandonAudioFocus() {
        val ctx = appContext ?: return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(focusChangeListener)
        }
    }

    private fun syncSystemSession() {
        val ctx = appContext ?: return
        DesktopLyricOverlayManager.sync(ctx, _state.value, MusicStore.prefs.value)
        if (_state.value.currentTrack != null && !_state.value.miniBarDismissed) {
            ExtensionAudioBridge.host?.updateSession(ctx, systemAudioSession)
        } else {
            ExtensionAudioBridge.host?.clearSession(ctx, this)
        }
    }
}
