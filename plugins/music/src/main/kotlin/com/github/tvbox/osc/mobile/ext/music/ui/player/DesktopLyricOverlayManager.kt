package com.github.tvbox.osc.mobile.ext.music.ui.player

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Toast
import com.github.tvbox.osc.mobile.ext.music.model.LrcParser
import com.github.tvbox.osc.mobile.ext.music.model.LyricLine
import com.github.tvbox.osc.mobile.ext.music.player.MusicPlaybackState
import com.github.tvbox.osc.mobile.ext.music.player.MusicPlayerController
import com.github.tvbox.osc.mobile.ext.music.store.MusicPreferencesState
import com.github.tvbox.osc.mobile.ext.music.store.MusicStore
import kotlin.math.abs

/**
 * 桌面悬浮歌词 + 顶部真·系统状态栏内嵌逐字歌词管理器：
 * - 完整接入六维无极样式（透明度 / 字号 / HSV 颜色 / 字体含自定义 TTF/OTF / 100..900 字重 / 0..3dp 描边，默认 0 无粗黑描边）
 * - 桌面词悬浮控制条采用 1.4dp 纤细几何矢量自绘图标，杜绝粗重按钮与系统 Emoji
 * - 顶部状态栏歌词开启 `LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS` + `FLAG_LAYOUT_NO_LIMITS`，直接渲染进屏幕最顶部 `0..statusBarHeight` 状态栏层
 */
object DesktopLyricOverlayManager {

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var hostVideoActive = false

    private var desktopContainer: LinearLayout? = null
    private var desktopToolbar: MinimalControlBarView? = null
    private var desktopKaraokeView: KaraokeCanvasView? = null
    private var desktopParams: WindowManager.LayoutParams? = null
    private var toolbarVisible = false

    private var topBarView: InStatusBarKaraokeView? = null
    private var topBarParams: WindowManager.LayoutParams? = null

    private var anchorPositionMs: Long = 0L
    private var anchorElapsedMs: Long = 0L
    private var latestPlayback = MusicPlaybackState()
    private var latestPrefs = MusicPreferencesState()

    private val autoHideToolbarRunnable = Runnable { setToolbarVisible(false) }

    fun canDrawOverlays(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(context) else true

    fun requestOverlayPermission(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            runCatching {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                Toast.makeText(context, "请开启 Koreplay「显示在其他应用上层」权限以显示状态栏/桌面歌词", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun onHostMediaActiveChanged(context: Context, active: Boolean) {
        hostVideoActive = active
        sync(context.applicationContext, latestPlayback, latestPrefs)
    }

    fun sync(
        context: Context,
        playback: MusicPlaybackState,
        prefs: MusicPreferencesState,
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { sync(context.applicationContext, playback, prefs) }
            return
        }
        val app = context.applicationContext
        latestPlayback = playback
        latestPrefs = prefs
        anchorPositionMs = playback.positionMs
        anchorElapsedMs = SystemClock.elapsedRealtime()

        val hasOverlayPerm = canDrawOverlays(app)
        val hasActiveTrack = playback.currentTrack != null && !playback.miniBarDismissed && !hostVideoActive

        // 1. 桌面悬浮歌词（全屏播放器展开时自动暂隐，收起或切桌面时常驻）
        val wantDesktop = hasActiveTrack && !playback.fullPlayerVisible && prefs.desktopLyricEnabled && hasOverlayPerm
        if (wantDesktop) {
            ensureDesktopWindow(app, prefs)
            updateDesktopWindowState(app, prefs)
        } else {
            removeDesktopWindow(app)
        }

        // 2. 顶部真·系统状态栏内嵌逐字歌词（直接落入 0..statusBarHeight 顶部挖孔状态栏区）
        val wantStatusBarOverlay = hasActiveTrack && prefs.statusBarLyricEnabled && prefs.statusBarTopOverlay && hasOverlayPerm
        if (wantStatusBarOverlay) {
            ensureInStatusBarWindow(app, prefs)
            updateInStatusBarWindowLayout(app, prefs)
            topBarView?.invalidate()
        } else {
            removeTopBarWindow(app)
        }
    }

    private fun livePositionMs(): Long {
        val base = anchorPositionMs
        return if (latestPlayback.playing) {
            base + (SystemClock.elapsedRealtime() - anchorElapsedMs).coerceAtLeast(0L)
        } else {
            base
        }
    }

    private fun setToolbarVisible(visible: Boolean) {
        toolbarVisible = visible && !latestPrefs.desktopLyricLocked
        desktopToolbar?.visibility = if (toolbarVisible) View.VISIBLE else View.GONE
        desktopToolbar?.invalidate()
        mainHandler.removeCallbacks(autoHideToolbarRunnable)
        if (toolbarVisible) {
            mainHandler.postDelayed(autoHideToolbarRunnable, 3_600L)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun ensureDesktopWindow(context: Context, prefs: MusicPreferencesState) {
        if (desktopContainer != null) return
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val dm = context.resources.displayMetrics
        val defaultY = (dm.heightPixels * 0.74f).toInt()
        val minY = minDesktopWindowY(context, prefs)
        val maxY = (dm.heightPixels - dp(context, 110)).coerceAtLeast(minY + dp(context, 24))
        val initialY = if (prefs.desktopLyricY >= 0) {
            prefs.desktopLyricY.coerceIn(minY, maxY)
        } else {
            defaultY.coerceIn(minY, maxY)
        }

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(context, 6), dp(context, 2), dp(context, 6), dp(context, 4))
        }

        val controlStrip = MinimalControlBarView(context).apply {
            visibility = View.GONE
        }
        val karaoke = KaraokeCanvasView(context)

        root.addView(
            controlStrip,
            LinearLayout.LayoutParams(dp(context, 224), dp(context, 30)).apply {
                bottomMargin = dp(context, 4)
            },
        )
        root.addView(
            karaoke,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ),
        )

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val lp = WindowManager.LayoutParams(
            (dm.widthPixels * 0.90f).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            buildDesktopWindowFlags(prefs.desktopLyricLocked),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = initialY
        }

        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        var downRawY = 0f
        var startParamY = 0
        var dragged = false

        karaoke.setOnTouchListener { _, event ->
            if (latestPrefs.desktopLyricLocked) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawY = event.rawY
                    startParamY = lp.y
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = event.rawY - downRawY
                    if (!dragged && abs(dy) > touchSlop) dragged = true
                    if (dragged) {
                        val dragMinY = minDesktopWindowY(context, latestPrefs)
                        val dragMaxY = (context.resources.displayMetrics.heightPixels - dp(context, 96)).coerceAtLeast(dragMinY + dp(context, 20))
                        lp.y = (startParamY + dy.toInt()).coerceIn(dragMinY, dragMaxY)
                        runCatching { wm.updateViewLayout(root, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragged) {
                        val savedY = lp.y
                        MusicStore.updatePrefs { it.copy(desktopLyricY = savedY) }
                    } else {
                        setToolbarVisible(!toolbarVisible)
                    }
                    true
                }
                else -> false
            }
        }

        runCatching {
            wm.addView(root, lp)
            desktopContainer = root
            desktopToolbar = controlStrip
            desktopKaraokeView = karaoke
            desktopParams = lp
        }
    }

    private fun updateDesktopWindowState(
        context: Context,
        prefs: MusicPreferencesState,
    ) {
        val root = desktopContainer ?: return
        val lp = desktopParams ?: return
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return

        val desiredFlags = buildDesktopWindowFlags(prefs.desktopLyricLocked)
        val minY = minDesktopWindowY(context, prefs)
        val clampedY = lp.y.coerceAtLeast(minY)
        if (lp.flags != desiredFlags || lp.y != clampedY) {
            lp.flags = desiredFlags
            lp.y = clampedY
            if (prefs.desktopLyricLocked) setToolbarVisible(false)
            runCatching { wm.updateViewLayout(root, lp) }
        }
        desktopToolbar?.invalidate()
        desktopKaraokeView?.requestLayout()
        desktopKaraokeView?.invalidate()
    }

    private fun buildDesktopWindowFlags(locked: Boolean): Int {
        var flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (locked) {
            flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        return flags
    }

    private fun removeDesktopWindow(context: Context) {
        mainHandler.removeCallbacks(autoHideToolbarRunnable)
        val view = desktopContainer ?: return
        desktopContainer = null
        desktopToolbar = null
        desktopKaraokeView = null
        desktopParams = null
        toolbarVisible = false
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        runCatching { wm.removeViewImmediate(view) }
    }

    private fun minDesktopWindowY(context: Context, prefs: MusicPreferencesState): Int {
        return if (prefs.statusBarLyricEnabled && prefs.statusBarTopOverlay) {
            systemStatusBarHeightPx(context) + dp(context, 14)
        } else {
            dp(context, 28)
        }
    }

    private fun systemStatusBarHeightPx(context: Context): Int {
        val resId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val h = if (resId > 0) context.resources.getDimensionPixelSize(resId) else 0
        return if (h > 0) h else dp(context, 32)
    }

    private fun ensureInStatusBarWindow(context: Context, prefs: MusicPreferencesState) {
        if (topBarView != null) return
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val dm = context.resources.displayMetrics
        val sbHeight = systemStatusBarHeightPx(context)
        val view = InStatusBarKaraokeView(context)
        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val lp = WindowManager.LayoutParams(
            (dm.widthPixels * prefs.statusBarLyricWidthFraction.coerceIn(0.22f, 0.85f)).toInt(),
            sbHeight,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = dpF(context, prefs.statusBarLyricOffsetX).toInt()
            y = dpF(context, prefs.statusBarLyricOffsetY).toInt()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        runCatching {
            wm.addView(view, lp)
            topBarView = view
            topBarParams = lp
        }
    }

    private fun updateInStatusBarWindowLayout(context: Context, prefs: MusicPreferencesState) {
        val view = topBarView ?: return
        val lp = topBarParams ?: return
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val dm = context.resources.displayMetrics
        val targetW = (dm.widthPixels * prefs.statusBarLyricWidthFraction.coerceIn(0.22f, 0.85f)).toInt()
        val targetX = dpF(context, prefs.statusBarLyricOffsetX).toInt()
        val targetY = dpF(context, prefs.statusBarLyricOffsetY).toInt()
        val targetH = systemStatusBarHeightPx(context)
        if (lp.width != targetW || lp.x != targetX || lp.y != targetY || lp.height != targetH) {
            lp.width = targetW
            lp.height = targetH
            lp.x = targetX
            lp.y = targetY
            runCatching { wm.updateViewLayout(view, lp) }
        }
    }

    private fun removeTopBarWindow(context: Context) {
        val view = topBarView ?: return
        topBarView = null
        topBarParams = null
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        runCatching { wm.removeViewImmediate(view) }
    }

    /**
     * 纤细现代玻璃控制条：纯 Canvas 1.4dp 精细几何线条绘制 6 个图标（上一首 / 播放暂停 / 下一首 / 样式 / 锁定 / 关闭）。
     */
    private class MinimalControlBarView(context: Context) : View(context) {
        private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xAA10141E.toInt()
            style = Paint.Style.FILL
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x2EFFFFFF
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 0.6f)
        }
        private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xF0FFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = dpF(context, 1.4f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val rect = RectF()
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val r = h / 2f
            rect.set(1f, 1f, w - 1f, h - 1f)
            canvas.drawRoundRect(rect, r, r, pillPaint)
            canvas.drawRoundRect(rect, r, r, borderPaint)

            val slotW = w / 6f
            val cy = h / 2f
            val s = dpF(context, 5.2f)

            // 0: Prev |<
            val cx0 = slotW * 0.5f
            canvas.drawLine(cx0 - s * 0.85f, cy - s * 0.85f, cx0 - s * 0.85f, cy + s * 0.85f, iconPaint)
            path.reset()
            path.moveTo(cx0 + s * 0.85f, cy - s * 0.85f)
            path.lineTo(cx0 - s * 0.45f, cy)
            path.lineTo(cx0 + s * 0.85f, cy + s * 0.85f)
            path.close()
            canvas.drawPath(path, iconPaint)

            // 1: Play / Pause
            val cx1 = slotW * 1.5f
            if (latestPlayback.playing) {
                canvas.drawLine(cx1 - s * 0.55f, cy - s * 0.9f, cx1 - s * 0.55f, cy + s * 0.9f, iconPaint)
                canvas.drawLine(cx1 + s * 0.55f, cy - s * 0.9f, cx1 + s * 0.55f, cy + s * 0.9f, iconPaint)
            } else {
                path.reset()
                path.moveTo(cx1 - s * 0.6f, cy - s * 0.95f)
                path.lineTo(cx1 + s * 0.95f, cy)
                path.lineTo(cx1 - s * 0.6f, cy + s * 0.95f)
                path.close()
                canvas.drawPath(path, iconPaint)
            }

            // 2: Next >|
            val cx2 = slotW * 2.5f
            path.reset()
            path.moveTo(cx2 - s * 0.85f, cy - s * 0.85f)
            path.lineTo(cx2 + s * 0.45f, cy)
            path.lineTo(cx2 - s * 0.85f, cy + s * 0.85f)
            path.close()
            canvas.drawPath(path, iconPaint)
            canvas.drawLine(cx2 + s * 0.85f, cy - s * 0.85f, cx2 + s * 0.85f, cy + s * 0.85f, iconPaint)

            // 3: Style Sliders (打开软件调样式)
            val cx3 = slotW * 3.5f
            canvas.drawLine(cx3 - s, cy - s * 0.55f, cx3 + s, cy - s * 0.55f, iconPaint)
            canvas.drawCircle(cx3 - s * 0.3f, cy - s * 0.55f, dpF(context, 1.5f), iconPaint)
            canvas.drawLine(cx3 - s, cy + s * 0.55f, cx3 + s, cy + s * 0.55f, iconPaint)
            canvas.drawCircle(cx3 + s * 0.35f, cy + s * 0.55f, dpF(context, 1.5f), iconPaint)

            // 4: Lock
            val cx4 = slotW * 4.5f
            rect.set(cx4 - s * 0.8f, cy - s * 0.1f, cx4 + s * 0.8f, cy + s * 0.95f)
            canvas.drawRoundRect(rect, dpF(context, 2f), dpF(context, 2f), iconPaint)
            rect.set(cx4 - s * 0.5f, cy - s * 0.95f, cx4 + s * 0.5f, cy - s * 0.1f)
            canvas.drawArc(rect, 180f, 180f, false, iconPaint)

            // 5: Close X
            val cx5 = slotW * 5.5f
            canvas.drawLine(cx5 - s * 0.7f, cy - s * 0.7f, cx5 + s * 0.7f, cy + s * 0.7f, iconPaint)
            canvas.drawLine(cx5 + s * 0.7f, cy - s * 0.7f, cx5 - s * 0.7f, cy + s * 0.7f, iconPaint)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                val idx = ((event.x / width.coerceAtLeast(1)) * 6f).toInt().coerceIn(0, 5)
                setToolbarVisible(true)
                when (idx) {
                    0 -> MusicPlayerController.skipPrevious()
                    1 -> MusicPlayerController.togglePlay()
                    2 -> MusicPlayerController.skipNext()
                    3 -> {
                        setToolbarVisible(false)
                        MusicPlayerController.setFullPlayerVisible(true)
                        runCatching {
                            context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
                                context.startActivity(
                                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                                )
                            }
                        }
                    }
                    4 -> {
                        setToolbarVisible(false)
                        MusicStore.updatePrefs { it.copy(desktopLyricLocked = true) }
                        Toast.makeText(context, "桌面歌词已锁定，下拉系统状态栏通知点「解锁词」即可解锁", Toast.LENGTH_LONG).show()
                    }
                    5 -> {
                        setToolbarVisible(false)
                        MusicStore.updatePrefs { it.copy(desktopLyricEnabled = false) }
                    }
                }
                invalidate()
                return true
            }
            return true
        }
    }

    /**
     * 离屏图层无极字重膨胀 + 纯净外描边 + 互斥裁剪扫词绘制器：
     * - 通过 [LyricStyleHelper.computeSteplessWeightExpandPx] 在不透明离屏层做连续矢量轮廓膨胀，100..900 全程丝滑无极粗细调节；
     * - 通过 `saveLayerAlpha` + `PorterDuff.Mode.CLEAR` 掏空字形内部笔画交叠区，手写体与半透明下零内部黑线、零重影；
     * - 已唱与未唱严格按互斥区间独立合成，杜绝半透明底色与高亮色二次叠印。
     */
    private val clearGlyphPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val clearWeightStrokePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val weightDilatePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val outerBorderPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val opaqueFillPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val softShadowPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private fun drawCleanKaraokeLine(
        canvas: Canvas,
        text: String,
        x: Float,
        baseline: Float,
        top: Float,
        bottom: Float,
        fullWidth: Float,
        sweepWidth: Float,
        weightExpandPx: Float,
        userStrokeRadiusPx: Float,
        strokeColorArgb: Int,
        unplayedColorArgb: Int,
        playedColorArgb: Int,
        measurePaint: TextPaint,
        ambientShadowOffsetPx: Float = 0f,
    ) {
        if (text.isEmpty() || bottom <= top || fullWidth <= 0f) return
        val tf = measurePaint.typeface
        val sizePx = measurePaint.textSize
        val ls = measurePaint.letterSpacing
        val textW = measurePaint.measureText(text)

        // 0. 无描边模式下补一层极轻单次环境投影，避免在纯白桌面壁纸上发飘且不产生双重阴影
        if (userStrokeRadiusPx <= 0.06f && ambientShadowOffsetPx > 0.1f) {
            val maxFillAlpha = maxOf((playedColorArgb ushr 24) and 0xFF, (unplayedColorArgb ushr 24) and 0xFF)
            val shadowA = (maxFillAlpha * 0.32f).toInt().coerceIn(0, 110)
            if (shadowA > 6) {
                val shLayer = canvas.saveLayerAlpha(0f, top, fullWidth, bottom, shadowA)
                softShadowPaint.typeface = tf
                softShadowPaint.textSize = sizePx
                softShadowPaint.letterSpacing = ls
                softShadowPaint.color = 0xFF000000.toInt()
                canvas.drawText(text, x, baseline + ambientShadowOffsetPx, softShadowPaint)
                if (weightExpandPx > 0.04f) {
                    weightDilatePaint.typeface = tf
                    weightDilatePaint.textSize = sizePx
                    weightDilatePaint.letterSpacing = ls
                    weightDilatePaint.strokeWidth = weightExpandPx * 2f
                    weightDilatePaint.color = 0xFF000000.toInt()
                    canvas.drawText(text, x, baseline + ambientShadowOffsetPx, weightDilatePaint)
                }
                canvas.restoreToCount(shLayer)
            }
        }

        // 1. 纯净外轮廓描边（包裹无极膨胀字形外沿并掏空字形内部）
        val strokeAlpha = (strokeColorArgb ushr 24) and 0xFF
        if (userStrokeRadiusPx > 0.06f && strokeAlpha > 3) {
            val sLayer = canvas.saveLayerAlpha(0f, top, fullWidth, bottom, strokeAlpha)
            outerBorderPaint.typeface = tf
            outerBorderPaint.textSize = sizePx
            outerBorderPaint.letterSpacing = ls
            outerBorderPaint.strokeWidth = (weightExpandPx + userStrokeRadiusPx) * 2f
            outerBorderPaint.color = strokeColorArgb or 0xFF000000.toInt()
            canvas.drawText(text, x, baseline, outerBorderPaint)

            clearGlyphPaint.typeface = tf
            clearGlyphPaint.textSize = sizePx
            clearGlyphPaint.letterSpacing = ls
            canvas.drawText(text, x, baseline, clearGlyphPaint)
            if (weightExpandPx > 0.04f) {
                clearWeightStrokePaint.typeface = tf
                clearWeightStrokePaint.textSize = sizePx
                clearWeightStrokePaint.letterSpacing = ls
                clearWeightStrokePaint.strokeWidth = weightExpandPx * 2f
                canvas.drawText(text, x, baseline, clearWeightStrokePaint)
            }
            canvas.restoreToCount(sLayer)
        }

        fun drawWeightedSegment(argb: Int, clipLeft: Float, clipRight: Float) {
            val alpha = (argb ushr 24) and 0xFF
            if (alpha <= 2 || clipRight <= clipLeft) return
            val segSave = canvas.save()
            canvas.clipRect(clipLeft, top, clipRight, bottom)
            val fLayer = canvas.saveLayerAlpha(clipLeft, top, clipRight, bottom, alpha)
            val opaque = argb or 0xFF000000.toInt()
            opaqueFillPaint.typeface = tf
            opaqueFillPaint.textSize = sizePx
            opaqueFillPaint.letterSpacing = ls
            opaqueFillPaint.color = opaque
            canvas.drawText(text, x, baseline, opaqueFillPaint)
            if (weightExpandPx > 0.04f) {
                weightDilatePaint.typeface = tf
                weightDilatePaint.textSize = sizePx
                weightDilatePaint.letterSpacing = ls
                weightDilatePaint.strokeWidth = weightExpandPx * 2f
                weightDilatePaint.color = opaque
                canvas.drawText(text, x, baseline, weightDilatePaint)
            }
            canvas.restoreToCount(fLayer)
            canvas.restoreToCount(segSave)
        }

        when {
            sweepWidth <= 0.5f -> {
                drawWeightedSegment(unplayedColorArgb, 0f, fullWidth)
            }
            sweepWidth >= textW - 0.5f -> {
                drawWeightedSegment(playedColorArgb, 0f, fullWidth)
            }
            else -> {
                val splitX = (x + sweepWidth).coerceIn(0f, fullWidth)
                drawWeightedSegment(playedColorArgb, 0f, splitX)
                drawWeightedSegment(unplayedColorArgb, splitX, fullWidth)
            }
        }
    }

    /**
     * 桌面双行逐字卡拉OK自绘视图：完整应用六维无极样式（100..900 真无极粗细 + 默认 0 描边清爽无粗框）。
     */
    private class KaraokeCanvasView(context: Context) : View(context) {
        private val mainMeasurePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        private val subMeasurePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val fontSp = latestPrefs.desktopLyricFontSp
            val h = sp(context, fontSp * 2.55f) + dp(context, 16)
            setMeasuredDimension(w, h)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val s = latestPlayback
            val p = latestPrefs
            val track = s.currentTrack ?: return

            val tf = LyricStyleHelper.resolveWeightedAndroidTypeface(p)
            val mainSizePx = spF(context, p.desktopLyricFontSp)
            val subSizePx = spF(context, (p.desktopLyricFontSp * 0.76f).coerceAtLeast(11f))
            val mainWeightExpandPx = LyricStyleHelper.computeSteplessWeightExpandPx(mainSizePx, p.lyricFontWeight)
            val subWeightExpandPx = LyricStyleHelper.computeSteplessWeightExpandPx(
                subSizePx,
                (p.lyricFontWeight - 100).coerceIn(100, 900),
            )
            val letterSp = LyricStyleHelper.computeSteplessLetterSpacingEm(p.lyricFontWeight)
            val userStrokeRadiusPx = dpF(context, p.lyricStrokeWidthDp)

            val playedColor = LyricStyleHelper.applyAlpha(p.lyricPlayedColor, p.lyricAlpha)
            val unplayedColor = LyricStyleHelper.applyAlpha(p.lyricUnplayedColor, p.lyricAlpha * 0.85f)
            val subColor = LyricStyleHelper.applyAlpha(p.lyricUnplayedColor, p.lyricAlpha * 0.72f)
            val strokeCol = LyricStyleHelper.applyAlpha(p.lyricStrokeColor, p.lyricAlpha)

            mainMeasurePaint.typeface = tf
            mainMeasurePaint.textSize = mainSizePx
            mainMeasurePaint.letterSpacing = letterSp

            subMeasurePaint.typeface = tf
            subMeasurePaint.textSize = subSizePx
            subMeasurePaint.letterSpacing = letterSp * 0.85f

            val posMs = livePositionMs()
            val idx = LrcParser.activeLineIndex(s.lyrics, posMs)
            val currentLine: LyricLine? = s.lyrics.getOrNull(idx)
            val nextLine: LyricLine? = s.lyrics.getOrNull(idx + 1)

            val rawMain = currentLine?.text?.takeIf { it.isNotBlank() }
                ?: "${track.title} - ${track.artist}"
            val rawSub = currentLine?.translation?.takeIf { it.isNotBlank() }
                ?: nextLine?.text.orEmpty()

            val padH = ((mainWeightExpandPx + userStrokeRadiusPx) * 2f + dpF(context, 8f)).toInt()
            val availW = (width - padH * 2).coerceAtLeast(dp(context, 80)).toFloat()
            val mainText = TextUtils.ellipsize(rawMain, mainMeasurePaint, availW, TextUtils.TruncateAt.END).toString()
            val subText = if (rawSub.isNotBlank()) {
                TextUtils.ellipsize(rawSub, subMeasurePaint, availW, TextUtils.TruncateAt.END).toString()
            } else ""

            val mainWidth = mainMeasurePaint.measureText(mainText)
            val mainX = ((width - mainWidth) / 2f).coerceAtLeast(dpF(context, 6f))
            val mainTopPad = dpF(context, 5f) + mainWeightExpandPx + userStrokeRadiusPx
            val mainBaseline = mainTopPad - mainMeasurePaint.fontMetrics.ascent
            val mainBottom = mainBaseline + mainMeasurePaint.fontMetrics.descent + (mainWeightExpandPx + userStrokeRadiusPx) * 2f + dpF(context, 3f)

            val sweepWidth = if (currentLine != null && p.wordByWordLyric) {
                val charProgress = LrcParser.computeHighlightChars(currentLine, posMs)
                    .coerceIn(0f, mainText.length.toFloat())
                val whole = charProgress.toInt().coerceIn(0, mainText.length)
                val rem = charProgress - whole
                val prefixW = mainMeasurePaint.measureText(mainText, 0, whole)
                val nextCharW = if (whole < mainText.length) {
                    mainMeasurePaint.measureText(mainText, whole, whole + 1) * rem
                } else 0f
                prefixW + nextCharW
            } else if (currentLine != null) {
                mainWidth
            } else {
                0f
            }

            drawCleanKaraokeLine(
                canvas = canvas,
                text = mainText,
                x = mainX,
                baseline = mainBaseline,
                top = 0f,
                bottom = mainBottom.coerceAtMost(height.toFloat()),
                fullWidth = width.toFloat(),
                sweepWidth = sweepWidth,
                weightExpandPx = mainWeightExpandPx,
                userStrokeRadiusPx = userStrokeRadiusPx,
                strokeColorArgb = strokeCol,
                unplayedColorArgb = unplayedColor,
                playedColorArgb = playedColor,
                measurePaint = mainMeasurePaint,
                ambientShadowOffsetPx = dpF(context, 0.9f),
            )

            if (subText.isNotEmpty()) {
                val subW = subMeasurePaint.measureText(subText)
                val subX = ((width - subW) / 2f).coerceAtLeast(dpF(context, 6f))
                val subBaseline = mainBaseline + dpF(context, 6f) - subMeasurePaint.fontMetrics.ascent + dpF(context, 1f)
                val subTop = (subBaseline + subMeasurePaint.fontMetrics.ascent - (subWeightExpandPx + userStrokeRadiusPx) * 2f - dpF(context, 2f)).coerceAtLeast(0f)
                drawCleanKaraokeLine(
                    canvas = canvas,
                    text = subText,
                    x = subX,
                    baseline = subBaseline,
                    top = subTop,
                    bottom = height.toFloat(),
                    fullWidth = width.toFloat(),
                    sweepWidth = 0f,
                    weightExpandPx = subWeightExpandPx,
                    userStrokeRadiusPx = userStrokeRadiusPx * 0.8f,
                    strokeColorArgb = strokeCol,
                    unplayedColorArgb = subColor,
                    playedColorArgb = subColor,
                    measurePaint = subMeasurePaint,
                    ambientShadowOffsetPx = dpF(context, 0.7f),
                )
            }

            if (s.playing && isAttachedToWindow) {
                postInvalidateDelayed(36L)
            }
        }
    }

    /**
     * 真·顶部系统状态栏内嵌逐字歌词视图：
     * 无黑底胶囊遮挡，直接悬浮在屏幕最顶端系统状态栏 (`0..statusBarHeight`) 中间空白区，浑然一体。
     */
    private class InStatusBarKaraokeView(context: Context) : View(context) {
        private val measurePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val s = latestPlayback
            val p = latestPrefs
            val track = s.currentTrack ?: return

            val tf = LyricStyleHelper.resolveWeightedAndroidTypeface(p)
            val sizePx = spF(context, p.statusBarLyricFontSp)
            val weightExpandPx = LyricStyleHelper.computeSteplessWeightExpandPx(sizePx, p.lyricFontWeight)
            val userStrokeRadiusPx = dpF(context, p.lyricStrokeWidthDp) * 0.82f
            val letterSp = LyricStyleHelper.computeSteplessLetterSpacingEm(p.lyricFontWeight)

            measurePaint.typeface = tf
            measurePaint.textSize = sizePx
            measurePaint.letterSpacing = letterSp

            val strokeCol = LyricStyleHelper.applyAlpha(p.lyricStrokeColor, p.lyricAlpha)
            val unplayedCol = LyricStyleHelper.applyAlpha(p.lyricUnplayedColor, p.lyricAlpha * 0.85f)
            val playedCol = LyricStyleHelper.applyAlpha(p.lyricPlayedColor, p.lyricAlpha)

            val posMs = livePositionMs()
            val idx = LrcParser.activeLineIndex(s.lyrics, posMs)
            val line = s.lyrics.getOrNull(idx)
            val raw = line?.text?.takeIf { it.isNotBlank() } ?: track.title
            val availW = (width - dp(context, 10)).coerceAtLeast(dp(context, 40)).toFloat()
            val text = TextUtils.ellipsize(raw, measurePaint, availW, TextUtils.TruncateAt.END).toString()

            val textW = measurePaint.measureText(text)
            val tx = ((width - textW) / 2f).coerceAtLeast(0f)
            val ty = (height - measurePaint.fontMetrics.bottom - measurePaint.fontMetrics.top) / 2f

            val sweepW = if (line != null && p.wordByWordLyric) {
                val cp = LrcParser.computeHighlightChars(line, posMs).coerceIn(0f, text.length.toFloat())
                val whole = cp.toInt().coerceIn(0, text.length)
                val rem = cp - whole
                measurePaint.measureText(text, 0, whole) +
                    if (whole < text.length) measurePaint.measureText(text, whole, whole + 1) * rem else 0f
            } else textW

            drawCleanKaraokeLine(
                canvas = canvas,
                text = text,
                x = tx,
                baseline = ty,
                top = 0f,
                bottom = height.toFloat(),
                fullWidth = width.toFloat(),
                sweepWidth = sweepW,
                weightExpandPx = weightExpandPx,
                userStrokeRadiusPx = userStrokeRadiusPx,
                strokeColorArgb = strokeCol,
                unplayedColorArgb = unplayedCol,
                playedColorArgb = playedCol,
                measurePaint = measurePaint,
                ambientShadowOffsetPx = dpF(context, 0.6f),
            )

            if (s.playing && isAttachedToWindow) {
                postInvalidateDelayed(40L)
            }
        }
    }

    private fun dp(context: Context, v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    private fun dpF(context: Context, v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, context.resources.displayMetrics)

    private fun sp(context: Context, v: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, context.resources.displayMetrics).toInt()

    private fun spF(context: Context, v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, context.resources.displayMetrics)
}
