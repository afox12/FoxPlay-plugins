package com.github.tvbox.osc.mobile.ext.novel.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.github.tvbox.osc.mobile.ext.novel.model.NovelBook
import com.github.tvbox.osc.mobile.ext.novel.model.NovelChapter
import com.github.tvbox.osc.mobile.ext.novel.provider.NovelSourceCoordinator
import com.github.tvbox.osc.mobile.ext.novel.store.NovelStore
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
import kotlinx.coroutines.launch
import java.util.Locale

data class NovelTtsState(
    val active: Boolean = false,
    val playing: Boolean = false,
    val engineReady: Boolean = false,
    val errorMessage: String = "",
    val book: NovelBook? = null,
    val chapters: List<NovelChapter> = emptyList(),
    val chapterIndex: Int = 0,
    val chapterTitle: String = "",
    val paragraphs: List<String> = emptyList(),
    val paragraphIndex: Int = 0,
    val speechRate: Float = 1.05f,
    val pitch: Float = 1.0f,
    val sleepTimerMinutes: Int = 0,          // 0 = off, -1 = finish current chapter, >0 = countdown minutes
    val sleepRemainingSeconds: Int = 0,
    val miniBarDismissed: Boolean = true,
) {
    val currentParagraphText: String
        get() = paragraphs.getOrElse(paragraphIndex) { "" }
}

/**
 * 全局阅读器激活会话与后台 TTS 听书控制器：
 * - 基于系统原生 TextToSpeech 实现离线/后台听书，支持 0.5x~2.5x 无极语速、0.7x~1.4x 音调、定时关闭与「播完本章停」
 * - 逐段朗读联动阅读器实时高亮跟随，章末自动拉取下一章无缝续播（熄屏后台亦可连续跨章朗读）
 * - 对接宿主 ExtensionAudioBridge（系统下拉媒体通知栏、锁屏与蓝牙耳机上一句/下一句/暂停控制），影视/直播/音乐起播时自动礼让焦点暂停
 */
object NovelTtsController {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(NovelTtsState())
    val state: StateFlow<NovelTtsState> = _state.asStateFlow()

    /** 当前全屏打开的阅读器书籍（null 表示未展开阅读器） */
    private val _activeReaderBook = MutableStateFlow<NovelBook?>(null)
    val activeReaderBook: StateFlow<NovelBook?> = _activeReaderBook.asStateFlow()

    private var appContext: Context? = null
    private var tts: TextToSpeech? = null
    @Volatile private var ttsInitialized = false
    @Volatile private var pendingSpeakAfterInit = false
    private var timerJob: Job? = null
    private var chapterLoadJob: Job? = null
    private var focusRequest: AudioFocusRequest? = null

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            -> pause()
        }
    }

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
            NovelStore.init(context.applicationContext)
        }
    }

    fun openReader(book: NovelBook) {
        val stored = NovelStore.findBook(book.bookKey) ?: book
        _activeReaderBook.value = stored
    }

    fun updateActiveReaderBook(book: NovelBook) {
        if (_activeReaderBook.value != null) {
            _activeReaderBook.value = book
        }
    }

    fun closeReader() {
        _activeReaderBook.value = null
    }

    private fun ensureTtsEngine(context: Context) {
        init(context)
        if (tts != null) return
        val appCtx = context.applicationContext
        tts = TextToSpeech(appCtx) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val engine = tts
                val langRes = engine?.setLanguage(Locale.SIMPLIFIED_CHINESE) ?: TextToSpeech.LANG_MISSING_DATA
                if (langRes == TextToSpeech.LANG_MISSING_DATA || langRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                    engine?.setLanguage(Locale.CHINESE)
                }
                engine?.setSpeechRate(_state.value.speechRate)
                engine?.setPitch(_state.value.pitch)
                engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}

                    override fun onDone(utteranceId: String?) {
                        scope.launch { onUtteranceCompleted(utteranceId) }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        scope.launch { onUtteranceCompleted(utteranceId) }
                    }
                })
                ttsInitialized = true
                _state.value = _state.value.copy(engineReady = true, errorMessage = "")
                if (pendingSpeakAfterInit && _state.value.playing) {
                    pendingSpeakAfterInit = false
                    speakCurrentParagraph()
                }
            } else {
                ttsInitialized = false
                _state.value = _state.value.copy(
                    engineReady = false,
                    playing = false,
                    errorMessage = "系统未安装中文 TTS 语音引擎",
                )
            }
        }
    }

    fun startSpeaking(
        context: Context,
        book: NovelBook,
        chapters: List<NovelChapter>,
        chapterIndex: Int,
        chapterTitle: String,
        paragraphs: List<String>,
        startParagraphIndex: Int = 0,
    ) {
        if (paragraphs.isEmpty()) return
        ensureTtsEngine(context)
        requestAudioFocus()

        val safeParagraph = startParagraphIndex.coerceIn(0, paragraphs.lastIndex)
        _state.value = _state.value.copy(
            active = true,
            playing = true,
            errorMessage = "",
            book = book,
            chapters = chapters,
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle,
            paragraphs = paragraphs,
            paragraphIndex = safeParagraph,
            miniBarDismissed = false,
        )
        if (ttsInitialized) {
            speakCurrentParagraph()
        } else {
            pendingSpeakAfterInit = true
        }
        syncHostAudioSession()
    }

    fun togglePlayPause(context: Context) {
        val s = _state.value
        if (s.playing) {
            pause()
        } else if (s.active && s.paragraphs.isNotEmpty()) {
            ensureTtsEngine(context)
            requestAudioFocus()
            _state.value = s.copy(playing = true, miniBarDismissed = false)
            if (ttsInitialized) speakCurrentParagraph() else pendingSpeakAfterInit = true
            syncHostAudioSession()
        }
    }

    fun pause() {
        if (!_state.value.playing && !pendingSpeakAfterInit) return
        pendingSpeakAfterInit = false
        runCatching { tts?.stop() }
        _state.value = _state.value.copy(playing = false)
        syncHostAudioSession()
    }

    fun onHostMediaBecameActive() {
        if (_state.value.playing) {
            pause()
        }
    }

    /** 关闭迷你听书底栏：停止朗读、清理系统通知，下次点击「听书」自动重新打开 */
    fun dismissMiniBarAndStop() {
        pendingSpeakAfterInit = false
        chapterLoadJob?.cancel()
        timerJob?.cancel()
        runCatching { tts?.stop() }
        abandonAudioFocus()
        _state.value = _state.value.copy(
            active = false,
            playing = false,
            miniBarDismissed = true,
            sleepTimerMinutes = 0,
            sleepRemainingSeconds = 0,
        )
        appContext?.let { ctx ->
            ExtensionAudioBridge.host?.clearSession(ctx, NovelTtsController)
        }
    }

    fun skipPreviousParagraph() {
        val s = _state.value
        if (!s.active || s.paragraphs.isEmpty()) return
        if (s.paragraphIndex > 0) {
            _state.value = s.copy(paragraphIndex = s.paragraphIndex - 1)
            if (s.playing) speakCurrentParagraph()
            syncHostAudioSession()
        } else if (s.chapterIndex > 0) {
            advanceToChapter(s.chapterIndex - 1, jumpToLastParagraph = false)
        }
    }

    fun skipNextParagraph() {
        val s = _state.value
        if (!s.active || s.paragraphs.isEmpty()) return
        if (s.paragraphIndex + 1 < s.paragraphs.size) {
            _state.value = s.copy(paragraphIndex = s.paragraphIndex + 1)
            if (s.playing) speakCurrentParagraph()
            syncHostAudioSession()
        } else if (s.chapterIndex + 1 < s.chapters.size) {
            advanceToChapter(s.chapterIndex + 1, jumpToLastParagraph = false)
        } else {
            pause()
        }
    }

    fun jumpToParagraph(index: Int) {
        val s = _state.value
        if (!s.active || index !in s.paragraphs.indices) return
        _state.value = s.copy(paragraphIndex = index)
        if (s.playing) speakCurrentParagraph()
        syncHostAudioSession()
    }

    fun setSpeechRate(rate: Float) {
        val clamped = rate.coerceIn(0.5f, 2.5f)
        _state.value = _state.value.copy(speechRate = clamped)
        runCatching { tts?.setSpeechRate(clamped) }
        if (_state.value.playing && ttsInitialized) {
            speakCurrentParagraph()
        }
    }

    fun setPitch(pitch: Float) {
        val clamped = pitch.coerceIn(0.7f, 1.4f)
        _state.value = _state.value.copy(pitch = clamped)
        runCatching { tts?.setPitch(clamped) }
        if (_state.value.playing && ttsInitialized) {
            speakCurrentParagraph()
        }
    }

    /**
     * @param minutes 0 = 关闭定时；-1 = 播完本章后自动暂停；>0 = 倒计时分钟数
     */
    fun setSleepTimer(minutes: Int) {
        timerJob?.cancel()
        if (minutes <= 0) {
            _state.value = _state.value.copy(
                sleepTimerMinutes = minutes,
                sleepRemainingSeconds = 0,
            )
            return
        }
        val totalSec = minutes * 60
        _state.value = _state.value.copy(
            sleepTimerMinutes = minutes,
            sleepRemainingSeconds = totalSec,
        )
        timerJob = scope.launch {
            var rem = totalSec
            while (rem > 0) {
                delay(1000L)
                if (_state.value.playing) {
                    rem--
                    _state.value = _state.value.copy(sleepRemainingSeconds = rem)
                }
            }
            _state.value = _state.value.copy(sleepTimerMinutes = 0, sleepRemainingSeconds = 0)
            pause()
        }
    }

    private fun speakCurrentParagraph() {
        val s = _state.value
        if (!s.playing || !ttsInitialized) return
        val text = s.paragraphs.getOrNull(s.paragraphIndex)?.trim().orEmpty()
        if (text.isEmpty()) {
            onUtteranceCompleted("utt_${s.chapterIndex}_${s.paragraphIndex}")
            return
        }
        val uttId = "utt_${s.chapterIndex}_${s.paragraphIndex}"
        val params = Bundle()
        tts?.setSpeechRate(s.speechRate)
        tts?.setPitch(s.pitch)
        // Split overly long single paragraphs (> 3500 chars) safely below Android TTS 4000-char limit
        val safeSpeech = if (text.length > 3600) text.take(3600) else text
        tts?.speak(safeSpeech, TextToSpeech.QUEUE_FLUSH, params, uttId)
    }

    private fun onUtteranceCompleted(utteranceId: String?) {
        val s = _state.value
        if (!s.playing || !s.active) return
        val expectedId = "utt_${s.chapterIndex}_${s.paragraphIndex}"
        if (utteranceId != null && utteranceId != expectedId) return

        if (s.paragraphIndex + 1 < s.paragraphs.size) {
            _state.value = s.copy(paragraphIndex = s.paragraphIndex + 1)
            speakCurrentParagraph()
            syncHostAudioSession()
        } else {
            // Reached end of current chapter
            if (s.sleepTimerMinutes == -1) {
                _state.value = s.copy(playing = false, sleepTimerMinutes = 0)
                syncHostAudioSession()
                return
            }
            if (s.chapterIndex + 1 < s.chapters.size) {
                advanceToChapter(s.chapterIndex + 1, jumpToLastParagraph = false)
            } else {
                pause()
            }
        }
    }

    private fun advanceToChapter(nextIndex: Int, jumpToLastParagraph: Boolean) {
        val s = _state.value
        val book = s.book ?: return
        val targetChapter = s.chapters.getOrNull(nextIndex) ?: return

        chapterLoadJob?.cancel()
        chapterLoadJob = scope.launch {
            runCatching {
                val content = NovelSourceCoordinator.loadChapterContent(
                    context = appContext,
                    book = book,
                    chapter = targetChapter,
                )
                val updatedBook = book.copy(
                    lastReadChapterIndex = nextIndex,
                    lastReadChapterTitle = targetChapter.title,
                    lastReadPageIndex = 0,
                    lastReadCharOffset = 0,
                )
                NovelStore.recordReadingProgress(updatedBook)
                updateActiveReaderBook(updatedBook)
                NovelSourceCoordinator.prefetchUpcomingChapters(appContext, updatedBook, s.chapters, nextIndex)

                val pIdx = if (jumpToLastParagraph) content.paragraphs.lastIndex.coerceAtLeast(0) else 0
                _state.value = _state.value.copy(
                    book = updatedBook,
                    chapterIndex = nextIndex,
                    chapterTitle = content.title,
                    paragraphs = content.paragraphs,
                    paragraphIndex = pIdx,
                )
                if (_state.value.playing) {
                    speakCurrentParagraph()
                }
                syncHostAudioSession()
            }.onFailure {
                pause()
            }
        }
    }

    private fun requestAudioFocus() {
        val ctx = appContext ?: return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setOnAudioFocusChangeListener(audioFocusListener)
                .build()
                .also { focusRequest = it }
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(audioFocusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
    }

    private fun abandonAudioFocus() {
        val ctx = appContext ?: return
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { am.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(audioFocusListener)
        }
    }

    private fun syncHostAudioSession() {
        val ctx = appContext ?: return
        val s = _state.value
        val book = s.book
        if (!s.active || book == null || s.miniBarDismissed) {
            ExtensionAudioBridge.host?.clearSession(ctx, NovelTtsController)
            return
        }
        val session = object : ExtensionAudioSession {
            override val owner: Any = NovelTtsController
            override val title: String = "${book.title} · ${s.chapterTitle}"
            override val subtitle: String = s.currentParagraphText.take(64).ifEmpty { book.author.ifEmpty { "正在听书" } }
            override val coverUrl: String = book.coverUrl
            override val playing: Boolean = s.playing
            override val duration: Long = (s.paragraphs.size.coerceAtLeast(1) * 1000L)
            override val position: Long = (s.paragraphIndex * 1000L)
            override val showFavoriteAction: Boolean = false
            override val showStatusBarLyricControls: Boolean = false

            override fun play() {
                if (!_state.value.playing) togglePlayPause(ctx)
            }

            override fun pause() {
                NovelTtsController.pause()
            }

            override fun seekTo(positionMs: Long) {
                val idx = (positionMs / 1000L).toInt().coerceIn(0, (s.paragraphs.size - 1).coerceAtLeast(0))
                jumpToParagraph(idx)
            }

            override fun skipToPrevious() {
                skipPreviousParagraph()
            }

            override fun skipToNext() {
                skipNextParagraph()
            }

            override fun onStopFromSystem() {
                dismissMiniBarAndStop()
            }
        }
        ExtensionAudioBridge.host?.updateSession(ctx, session)
    }
}
