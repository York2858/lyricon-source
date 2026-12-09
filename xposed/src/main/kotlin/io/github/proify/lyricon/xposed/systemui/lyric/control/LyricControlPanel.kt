/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.systemui.lyric.control

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.view.setPadding
import io.github.proify.android.extensions.dp
import io.github.proify.lyricon.app.activity.lyric.immersive.MediaPanelBackdropView
import io.github.proify.lyricon.lyric.model.Song
import io.github.proify.lyricon.xposed.BuildConfig
import io.github.proify.lyricon.xposed.systemui.util.MediaTrackMeta
import java.util.Locale
import java.util.function.Consumer
import kotlin.math.abs

/**
 * 状态栏歌词控制面板的内容视图（卡片本体）。
 *
 * 布局结构（全部代码构建，运行在 SystemUI 进程内）：
 *  [封面] [歌名 / 歌手]
 *  [当前时间] [进度条] [总时长]
 *  [喜爱] [上一首] [播放/暂停] [下一首] [沉浸歌词]
 *
 * 面板持有全部子视图引用并封装更新方法（歌曲、进度、封面、背景取色），
 * 交互则通过 [ActionListener] 回抛给宿主（[LyricControlPopup]）。
 *
 * @author Tomakino
 * @since 2026
 */
@Suppress("JoinDeclarationAndAssignment")
@SuppressLint("ClickableViewAccessibility")
class LyricControlPanel(context: Context) : FrameLayout(context) {

    /** 面板交互回调。 */
    interface ActionListener {
        fun onPrevious()
        fun onTogglePlay()
        fun onNext()
        fun onSeekTo(position: Long)
        fun onImmersiveLyrics(button: View)
        fun onCover(button: View)
        fun onTitle(button: View)
        fun onFavorite(button: View)
    }

    var actionListener: ActionListener? = null

    // ---- 视图（在 init 中创建并组装） ----
    private val card: FrameLayout
    private val content: LinearLayout
    private var palette = MediaPanelPalette.Default
    private val glass = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(palette.glassTop, palette.glassBottom)
    ).apply { cornerRadius = CARD_RADIUS_DP.dp.toFloat() }
    private val edgeGlow = MediaPanelEdgeGlow(CARD_RADIUS_DP.dp.toFloat(), palette.fill)
    private var blur: Drawable? = null
    private var blurEnabled = false
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val blurListener = Consumer<Boolean> { enabled ->
        blurEnabled = enabled
        updateGlassBlur()
    }
    private var backdrop: MediaPanelBackdropView? = null
    private var coverBitmap: Bitmap? = null
    private var customBackground: Bitmap? = null
    private var backdropPreferences: Map<String, *> = emptyMap<String, Any>()
    private var backdropPlaying = false
    private var backdropPosition = 0L
    private val coverView: ImageView

    /**
     * 标题视图：跑马灯专用（[MarqueeTitleView]）。
     * 弹窗是非焦点 PopupWindow（isFocusable = false），窗口与标题视图都拿不到焦点，
     * 原生 TextView 的跑马灯会因焦点缺失/窗口焦点回调而被停掉、反复重置；
     * [MarqueeTitleView] 自带帧循环滚动实现，不依赖系统跑马灯，行为稳定。
     */
    private val titleView: MarqueeTitleView
    private val artistView: TextView
    private val seekBar: MediaPanelSeekBar
    private val currentTimeView: TextView
    private val totalTimeView: TextView
    private val previousButton: ImageView
    private val playButton: ImageView
    private val nextButton: ImageView
    private val lyricsButton: ImageView
    private val favoriteButton: ImageView
    private var favoriteIconFilled = false

    /** 模块（宿主 App）Resources，用于加载自带图标。 */
    private val moduleRes: Resources = ControlUi.moduleResources(context)

    /** 通过名称缓存的 drawable 资源 ID，避免重复反射查找。 */
    private val drawableIdCache = mutableMapOf<String, Int>()

    /**
     * 根据 drawable 资源名称获取资源 ID，结果会缓存以避免重复查找。
     *
     * @param name drawable 资源名称（不含扩展名）
     * @return 资源 ID，找不到时返回 0
     */
    @SuppressLint("DiscouragedApi")
    private fun drawableId(name: String): Int {
        return drawableIdCache.getOrPut(name) {
            moduleRes.getIdentifier(name, "drawable", BuildConfig.APP_PACKAGE_NAME)
        }
    }

    /** 当前歌曲时长（毫秒），进度换算的数据源。 */
    private var songDurationMs: Long = 0

    /** 用户是否正在拖动进度条（期间抑制外部进度刷新）。 */
    private var isSeeking: Boolean = false

    /** 刚体锁定：最近一次拖动释放后的 seek 目标位置（[NO_SEEK_TARGET] 表示未锁定）。 */
    private var seekTargetPosition: Long = NO_SEEK_TARGET

    /** 最近一次绑定的标题，用于识别"是否真的切歌"。 */
    private var lastBoundTitle: String? = null

    /** 刚体锁定的最长持续时间（毫秒时间戳），超时兜底恢复外部刷新。 */
    private var seekLockExpireAt: Long = 0L


    init {

        content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(CARD_PADDING_DP.dp, CARD_PADDING_DP.dp, CARD_PADDING_DP.dp, CARD_BOTTOM_PADDING_DP.dp)
        }
        card = object : FrameLayout(context) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                measureChild(content, widthMeasureSpec, heightMeasureSpec)
                setMeasuredDimension(resolveSize(content.measuredWidth, widthMeasureSpec), resolveSize(content.measuredHeight, heightMeasureSpec))
                backdrop?.measure(MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY))
            }
        }.apply {
            clipToOutline = true
            outlineProvider = G2RoundedCorner.outlineProvider(CARD_RADIUS_DP.dp.toFloat())
            background = glass
            foreground = edgeGlow
            addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            setOnClickListener { actionListener?.onImmersiveLyrics(it) }
        }

        coverView = ImageView(context).apply {
            contentDescription = "打开音乐解读"
            setOnClickListener { actionListener?.onCover(it) }
            layoutParams = LinearLayout.LayoutParams(COVER_SIZE_DP.dp, COVER_SIZE_DP.dp)
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = G2RoundedCorner.outlineProvider(COVER_RADIUS_DP.dp.toFloat())
            background = ControlUi.roundedDrawable(
                COVER_PLACEHOLDER_COLOR, COVER_RADIUS_DP.dp.toFloat()
            )
        }

        titleView = MarqueeTitleView(context).apply {
            contentDescription = "歌名，打开 Lyrico"
            setOnClickListener { actionListener?.onTitle(it) }
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, TITLE_TEXT_SIZE_SP, resources.displayMetrics)
            textColor = TEXT_COLOR_PRIMARY
            textTypeface = Typeface.create(Typeface.DEFAULT, 700, false)
            // 单行、滚动与渐隐参数均由 MarqueeTitleView 内部管理
        }

        artistView = TextView(context).apply {
            contentDescription = "歌手"
            textSize = ARTIST_TEXT_SIZE_SP
            setTextColor(TEXT_COLOR_SECONDARY)
            typeface = Typeface.create(Typeface.DEFAULT, 500, false)
            includeFontPadding = false
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }

        seekBar = MediaPanelSeekBar(context).apply {
            contentDescription = "播放进度"
            max = SEEK_MAX
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                    updateTrail()
                    if (fromUser) {
                        currentTimeView.text = formatTime(progressToPosition(progress))
                    }
                }

                override fun onStartTrackingTouch(sb: SeekBar) {
                    isSeeking = true
                }

                override fun onStopTrackingTouch(sb: SeekBar) {
                    isSeeking = false
                    val target = progressToPosition(sb.progress)
                    // 进入刚体锁定：等待播放器上报位置接近目标（或超时）前，
                    // 抑制外部进度刷新，避免 seek 生效前被旧位置覆盖来回跳动
                    seekTargetPosition = target
                    seekLockExpireAt = SystemClock.uptimeMillis() + SEEK_LOCK_DURATION_MS
                    actionListener?.onSeekTo(target)
                }
            })
            setPadding(0)
        }

        currentTimeView = timeLabel(Gravity.LEFT)
        totalTimeView = timeLabel(Gravity.RIGHT)

        previousButton = ImageView(context).apply {
            contentDescription = "上一首"
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(6.5f.dp)
            setImageDrawable(
                moduleRes.getDrawable(
                    drawableId("sui_control_skip_previous_fill1_24px"),
                    context.theme
                )
            )
            setOnTouchListener(ControlUi.pressFeedbackListener())
            setOnClickListener { actionListener?.onPrevious() }
        }

        playButton = ImageView(context).apply {
            setImageDrawable(playPauseIcon(playing = false))
            contentDescription = "播放"
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(5.dp)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(PLAY_BUTTON_COLOR)
            }
            setOnTouchListener(ControlUi.pressFeedbackListener())
            setOnClickListener { actionListener?.onTogglePlay() }
        }

        nextButton = ImageView(context).apply {
            contentDescription = "下一首"
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(6.5f.dp)
            setImageDrawable(
                moduleRes.getDrawable(
                    drawableId("sui_control_skip_next_fill1_24px"),
                    context.theme
                )
            )
            setOnTouchListener(ControlUi.pressFeedbackListener())
            setOnClickListener { actionListener?.onNext() }
        }

        favoriteButton = ImageView(context).apply {
            setPadding(10.dp)
            setImageDrawable(moduleRes.getDrawable(drawableId("sui_control_favorite"), context.theme))
            imageTintList = android.content.res.ColorStateList.valueOf(TEXT_COLOR_PRIMARY)
            contentDescription = "喜爱"
            tooltipText = contentDescription
            setOnTouchListener(ControlUi.pressFeedbackListener())
            setOnClickListener { v -> actionListener?.onFavorite(v) }
        }

        lyricsButton = ImageView(context).apply {
            setPadding(10.dp)
            setImageDrawable(
                moduleRes.getDrawable(
                    drawableId("sui_control_immersive_lyrics"),
                    context.theme
                )
            )
            setOnTouchListener(ControlUi.pressFeedbackListener())
            contentDescription = "沉浸歌词"
            tooltipText = contentDescription
            setOnClickListener { v -> actionListener?.onImmersiveLyrics(v) }
        }

        buildInfoRow()
        buildActionRow()

        // 允许卡片平移时不被父容器裁剪（overscroll 效果需要）
        clipChildren = false
        clipToPadding = false

        addView(
            card,
            LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            )
        )

        bindSong(song = null, position = 0L)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && isHardwareAccelerated) {
            windowManager?.addCrossWindowBlurEnabledListener(context.mainExecutor, blurListener)
        }
    }

    override fun onDetachedFromWindow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            windowManager?.removeCrossWindowBlurEnabledListener(blurListener)
        }
        blurEnabled = false
        updateGlassBlur()
        blur = null
        super.onDetachedFromWindow()
    }

    private fun updateGlassBlur() {
        if (blurEnabled && backdrop == null && isAttachedToWindow) {
            if (card.background !== glass) return
            val drawable = blur ?: createGlassBlur()?.also { blur = it } ?: return
            drawable.alpha = 255
            card.background = LayerDrawable(arrayOf(drawable, glass))
        } else if (card.background !== glass) {
            blur?.alpha = 0
            card.background = glass
        }
    }

    /** PopupWindow 没有 Window 实例，向已挂载的窗口根视图请求卡片范围的模糊。 */
    @SuppressLint("DiscouragedPrivateApi", "PrivateApi")
    private fun createGlassBlur(): Drawable? = runCatching {
        val root = View::class.java.getMethod("getViewRootImpl").invoke(this)
        val drawable = root.javaClass.getMethod("createBackgroundBlurDrawable").invoke(root) as Drawable
        val type = drawable.javaClass
        type.getMethod("setCornerRadius", Float::class.javaPrimitiveType).invoke(drawable, CARD_RADIUS_DP.dp.toFloat())
        type.getMethod("setBlurRadius", Int::class.javaPrimitiveType).invoke(drawable, CARD_BLUR_RADIUS_DP.dp)
        drawable
    }.getOrNull()

    /**
     * 消费未被子视图处理的触摸事件，确保事件链不断（UP/CANCEL 一定能到达）。
     * 仅在没有子视图消费 DOWN 时被调用（即点击空白区域），不影响子视图正常工作。
     */
    override fun onTouchEvent(ev: MotionEvent): Boolean = true

    // -------------------------------------------------------------------------
    // 触摸效果：按压缩放 + 垂直 Overscroll 越界回弹
    // -------------------------------------------------------------------------

    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchMode = TOUCH_MODE_UNDECIDED
    private var touchOverscroll = false

    /** DOWN 时是否在子控件上（按钮、SeekBar），用于跳过卡片按压。 */
    private var touchOnChild = false

    /** 正在进行的弹簧回弹动画，用于快速触摸时取消。 */
    private var springAnimator: ValueAnimator? = null

    /**
     * 标准 ViewGroup 事件分发，在子视图分发前处理卡片触摸效果。
     *
     * 规则：
     * - 点在子控件上：不做 card 按压，子控件自己的 pressFeedback 正常工作
     * - 点在空白区域：card 按压缩放，松手回弹
     * - 垂直拖动（任何位置）：overscroll，松手弹簧回弹
     * - 水平拖动：不拦截，SeekBar 正常工作
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.action) {
            MotionEvent.ACTION_DOWN -> {
                touchDownX = ev.rawX
                touchDownY = ev.rawY
                touchMode = TOUCH_MODE_UNDECIDED
                touchOverscroll = false
                touchOnChild = isTouchOnChild(ev)
                // 取消可能正在进行的弹簧回弹动画，重置位移
                springAnimator?.cancel()
                springAnimator = null
                card.translationY = 0f
                // 只在空白区域做按压缩放
                if (!touchOnChild) {
                    card.animate().cancel()
                    card.animate().scaleX(TOUCH_PRESS_SCALE).scaleY(TOUCH_PRESS_SCALE)
                        .setDuration(TOUCH_PRESS_DOWN_MS)
                        .setInterpolator(ControlAnimations.PRESS_DOWN_INTERPOLATOR)
                        .start()
                }
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - touchDownX
                val dy = ev.rawY - touchDownY
                val threshold = TOUCH_DIR_THRESHOLD_DP.dp.toFloat()

                if (touchMode == TOUCH_MODE_UNDECIDED
                    && (abs(dx) > threshold || abs(dy) > threshold)
                ) {
                    touchMode =
                        if (abs(dy) > abs(dx)) TOUCH_MODE_VERTICAL else TOUCH_MODE_HORIZONTAL
                    if (touchMode == TOUCH_MODE_HORIZONTAL) {
                        // 水平：恢复按压（如有），不拦截
                        if (!touchOnChild) {
                            animateCardPressUp()
                        }
                    }
                }

                if (touchMode == TOUCH_MODE_VERTICAL) {
                    if (!touchOverscroll) {
                        // 首次进入 overscroll：恢复按压（如有）
                        if (!touchOnChild) {
                            animateCardPressUp()
                        }
                        touchOverscroll = true

                        // 向子 View 发送 CANCEL，清除其 pressed 状态，
                        // 防止垂直拖动结束后松手仍误触发子 View 的 click 事件
                        val cancel = MotionEvent.obtain(ev).apply {
                            action = MotionEvent.ACTION_CANCEL
                        }
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                    }
                    // 限制最大移动范围为 TOUCH_MAX_DP，避免超出 PopupWindow 窗口 Surface 被裁剪
                    val maxPx = TOUCH_MAX_DP.dp.toFloat()
                    // 统一线性阻尼：全程 dy * DAMPEN，平滑逼近上限
                    card.translationY = (dy * TOUCH_DAMPEN).coerceIn(-maxPx, maxPx)
                    return true // 拦截垂直拖动
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasOverscroll = touchOverscroll
                if (wasOverscroll && card.translationY != 0f) {
                    springAnimator = ValueAnimator.ofFloat(card.translationY, 0f).apply {
                        duration = TOUCH_SPRING_MS
                        interpolator = OvershootInterpolator(TOUCH_BOUNCE)
                        addUpdateListener { card.translationY = it.animatedValue as Float }
                        start()
                    }
                } else if (!wasOverscroll && !touchOnChild) {
                    // 空白区域按压恢复
                    animateCardPressUp()
                }
                touchOverscroll = false
                touchMode = TOUCH_MODE_UNDECIDED
                touchOnChild = false
                // 垂直拦截结束后不再派发 UP 给子 View（已在 CANCEL 时清理状态）
                if (wasOverscroll) return true
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    /** 卡片按压缩放恢复动画（仅缩放，无透明度变化）。 */
    private fun animateCardPressUp() {
        card.animate().cancel()
        card.animate().scaleX(1f).scaleY(1f)
            .setDuration(TOUCH_PRESS_UP_MS)
            .setInterpolator(ControlAnimations.PRESS_UP_INTERPOLATOR)
            .start()
    }

    /**
     * 判断触摸点是否落在 card 的可交互子控件上（按钮、SeekBar）。
     * ev.x/y 是相对 Panel 的坐标，减去 card 的 layout 位置即得到 card 本地坐标。
     */
    private fun isTouchOnChild(ev: MotionEvent): Boolean {
        val cx = (ev.x - card.left).toInt()
        val cy = (ev.y - card.top).toInt()
        return hasInteractiveDescendant(card, cx, cy)
    }

    private fun hasInteractiveDescendant(parent: ViewGroup, x: Int, y: Int): Boolean {
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (x < child.left || x >= child.right || y < child.top || y >= child.bottom) continue
            if (child.isClickable || child is SeekBar) return true
            if (child is ViewGroup && hasInteractiveDescendant(
                    child,
                    x - child.left,
                    y - child.top
                )
            ) return true
        }
        return false
    }

    // -------------------------------------------------------------------------
    // 对外更新接口
    // -------------------------------------------------------------------------

    /**
     * 切换歌曲：刷新歌名/歌手/总时长与进度。
     *
     * @param systemMeta 系统媒体会话元数据，优先于 Song 的同名字段；
     *                   某个字段缺失时回退到 Song。
     */
    fun setFavorite(favorite: Boolean, busy: Boolean = false, available: Boolean = true) {
        if (favoriteIconFilled != favorite) {
            favoriteIconFilled = favorite
            favoriteButton.setImageDrawable(moduleRes.getDrawable(drawableId(
                if (favorite) "sui_control_favorite_filled" else "sui_control_favorite"), context.theme)
                .mutate().apply { setTint(TEXT_COLOR_PRIMARY) })
            favoriteButton.contentDescription = if (favorite) "取消喜爱" else "喜爱"
            favoriteButton.tooltipText = favoriteButton.contentDescription
        }
        favoriteButton.isEnabled = available && !busy
        favoriteButton.alpha = if (busy || !available) .45f else 1f
    }

    fun bindSong(
        song: Song?,
        position: Long,
        systemMeta: MediaTrackMeta.TrackMeta? = null
    ) {
        val title = systemMeta?.title ?: song?.name
        val artist = systemMeta?.artist ?: (song?.artist).orEmpty()
        val newDurationMs = systemMeta?.durationMs ?: song?.duration ?: 0L
        val titleText = title ?: TITLE_WHEN_NO_SONG

        // 仅真正切歌（标题或时长变化）时解除 seek 锁定；
        // 同歌元数据刷新不重置，避免打断锁定导致 seek 回跳
        val trackChanged = titleText != lastBoundTitle || newDurationMs != songDurationMs
        if (trackChanged) {
            seekTargetPosition = NO_SEEK_TARGET
        }
        lastBoundTitle = titleText
        songDurationMs = newDurationMs

        // 标题为自绘 View，其 text setter 内部已做"文本相同则不刷新"
        titleView.text = titleText

        setTextIfChanged(artistView, artist)
        setTextIfChanged(totalTimeView, formatTime(songDurationMs))

        updatePosition(position)
        if (trackChanged) seekBar.updateTrail(animate = false)
    }

    /** 刷新进度（拖动或刚体锁定期间忽略外部刷新）。 */
    fun updatePosition(position: Long) {
        backdropPosition = position
        updateBackdrop()
        if (isSeeking) return
        if (isSeekLocked(position)) return
        seekBar.progress = positionToProgress(position)
        setTextIfChanged(currentTimeView, formatTime(position))
    }

    private fun setTextIfChanged(view: TextView, text: String) {
        if (view.text.toString() != text) view.text = text
    }

    /**
     * 是否仍处于 seek 刚体锁定：播放器上报位置接近目标（容差内）或锁定超时后解锁。
     * 容差覆盖 1s 粒度的位置上报；超时兜底防止 seek 无效时 UI 长期卡在目标位置。
     */
    private fun isSeekLocked(position: Long): Boolean {
        val target = seekTargetPosition
        if (target == NO_SEEK_TARGET) return false
        val reached = abs(position - target) <= SEEK_TARGET_TOLERANCE_MS
        val timedOut = SystemClock.uptimeMillis() >= seekLockExpireAt
        if (reached || timedOut) {
            seekTargetPosition = NO_SEEK_TARGET
            return false
        }
        return true
    }

    /** 刷新播放/暂停图标。 */
    fun setPlaying(playing: Boolean) {
        playButton.setImageDrawable(playPauseIcon(playing))
        playButton.contentDescription = if (playing) "暂停" else "播放"
        backdropPlaying = playing
        updateBackdrop()
    }

    /** 设置封面图片。 */
    fun setCover(bitmap: Bitmap?) = setCover(bitmap, MediaPanelPalette.from(bitmap))

    internal fun setCover(bitmap: Bitmap?, newPalette: MediaPanelPalette) {
        if (bitmap == null) coverView.setImageDrawable(null) else coverView.setImageBitmap(bitmap)
        coverBitmap = bitmap
        if (palette != newPalette) {
            palette = newPalette
            seekBar.setPalette(palette)
            glass.colors = intArrayOf(palette.glassTop, palette.glassBottom)
            edgeGlow.setColor(palette.fill)
        }
        updateBackdrop()
    }

    /** 用户选过的沉浸背景也用于媒体栏。 */
    fun setAppearance(preferences: Map<String, *>, custom: Bitmap? = null) {
        backdropPreferences = preferences
        customBackground = custom
        val mode = (preferences["background_mode"] as? Number)?.toInt()
        if (mode != null && mode in 0..4) {
            if (backdrop == null) {
                val moduleContext = context.createPackageContext(BuildConfig.APP_PACKAGE_NAME, Context.CONTEXT_IGNORE_SECURITY)
                val backdropContext = object : android.view.ContextThemeWrapper(moduleContext, android.R.style.Theme_Material_NoActionBar) {
                    override fun getApplicationContext(): Context = context.applicationContext ?: context
                    override fun registerComponentCallbacks(callback: android.content.ComponentCallbacks) = applicationContext.registerComponentCallbacks(callback)
                    override fun unregisterComponentCallbacks(callback: android.content.ComponentCallbacks) = applicationContext.unregisterComponentCallbacks(callback)
                }
                backdrop = MediaPanelBackdropView(backdropContext).also {
                    card.addView(it, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
                }
            }
        } else {
            backdrop?.let { card.removeView(it) }
            backdrop = null
        }
        updateGlassBlur()
        updateBackdrop()
    }

    private fun updateBackdrop() {
        backdrop?.update(coverBitmap, backdropPreferences, backdropPlaying, backdropPosition, customBackground)
    }

    // -------------------------------------------------------------------------
    // 布局组装
    // -------------------------------------------------------------------------

    private fun timeLabel(alignment: Int) = TextView(context).apply {
        gravity = alignment or Gravity.CENTER_VERTICAL
        textSize = TIME_TEXT_SIZE_SP
        setTextColor(TIME_COLOR)
        typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        fontFeatureSettings = "tnum"
        includeFontPadding = false
        minWidth = TIME_LABEL_WIDTH_DP.dp
        isSingleLine = true
    }

    private fun buildInfoRow() {
        val titleColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleColumn.addView(titleView)
        titleColumn.addView(artistView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = METADATA_LINE_GAP_DP.dp })

        val infoRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        infoRow.addView(coverView)
        infoRow.addView(titleColumn, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
        ).apply { marginStart = COVER_TITLE_GAP_DP.dp })
        content.addView(infoRow)

        val seekRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        seekRow.addView(currentTimeView)
        seekRow.addView(seekBar, LinearLayout.LayoutParams(0, SEEK_TOUCH_HEIGHT_DP.dp, 1f).apply {
            leftMargin = SEEK_LABEL_GAP_DP.dp
            rightMargin = SEEK_LABEL_GAP_DP.dp
        })
        seekRow.addView(totalTimeView)
        content.addView(seekRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = SEEK_ROW_TOP_MARGIN_DP.dp })
    }

    private fun buildActionRow() {
        val row = PlaybackControlRow(context, BUTTON_SIZE_DP.dp, TRANSPORT_SPACING_DP.dp).apply {
            addView(favoriteButton)
            addView(previousButton)
            addView(playButton)
            addView(nextButton)
            addView(lyricsButton)
        }

        content.addView(
            row,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
    }

    // -------------------------------------------------------------------------
    // 图标 / 进度与时间换算
    // -------------------------------------------------------------------------

    private fun playPauseIcon(playing: Boolean): Drawable {
        val iconId = if (playing) drawableId("sui_control_pause_fill1_24px")
        else drawableId("sui_control_play_arrow_fill1_24px")
        return moduleRes.getDrawable(iconId, context.theme)
    }

    private fun positionToProgress(position: Long): Int {
        if (songDurationMs <= 0) return 0
        return ((position * SEEK_MAX) / songDurationMs).toInt().coerceIn(0, SEEK_MAX)
    }

    private fun progressToPosition(progress: Int): Long = songDurationMs * progress / SEEK_MAX

    private fun formatTime(ms: Long): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val minutes = totalSec / 60
        val seconds = totalSec % 60
        return "%02d:%02d".format(Locale.ROOT, minutes, seconds)
    }

    // -------------------------------------------------------------------------
    // 常量
    // -------------------------------------------------------------------------

    private companion object {
        const val CARD_RADIUS_DP = 28
        const val CARD_BLUR_RADIUS_DP = 36
        const val COVER_RADIUS_DP = 12
        const val COVER_SIZE_DP = 44
        const val CARD_PADDING_DP = 16
        const val CARD_BOTTOM_PADDING_DP = 10

        const val COVER_TITLE_GAP_DP = 7
        const val METADATA_LINE_GAP_DP = 8
        const val SEEK_ROW_TOP_MARGIN_DP = 3
        const val SEEK_LABEL_GAP_DP = 5
        const val SEEK_TOUCH_HEIGHT_DP = 26
        const val TIME_LABEL_WIDTH_DP = 30
        const val BUTTON_SIZE_DP = 42
        const val TRANSPORT_SPACING_DP = 65
        const val SEEK_MAX = 1000

        /** 无 seek 锁定目标。 */
        const val NO_SEEK_TARGET = Long.MIN_VALUE

        /** 刚体锁定最长持续时间（毫秒）。 */
        const val SEEK_LOCK_DURATION_MS = 1200L

        /** 判定"已到达 seek 目标"的容差（毫秒，覆盖 1s 位置上报粒度）。 */
        const val SEEK_TARGET_TOLERANCE_MS = 2000L

        const val TITLE_TEXT_SIZE_SP = 16f
        const val ARTIST_TEXT_SIZE_SP = 14f
        const val TIME_TEXT_SIZE_SP = 11f

        const val TITLE_WHEN_NO_SONG = "未在播放"
        val COVER_PLACEHOLDER_COLOR = Color.argb(70, 255, 255, 255)
        const val TEXT_COLOR_PRIMARY = Color.WHITE
        val TEXT_COLOR_SECONDARY = Color.rgb(157, 157, 157)
        val TIME_COLOR = Color.rgb(166, 166, 166)
        val PLAY_BUTTON_COLOR = Color.argb(40, 210, 222, 255)

        // ---- 卡片触摸效果 ----
        const val TOUCH_PRESS_SCALE = 0.97f
        const val TOUCH_PRESS_DOWN_MS = 60L
        const val TOUCH_PRESS_UP_MS = 200L
        const val TOUCH_DIR_THRESHOLD_DP = 8
        const val TOUCH_MAX_DP = 30
        const val TOUCH_DAMPEN = 0.25f
        const val TOUCH_SPRING_MS = 400L
        const val TOUCH_BOUNCE = 0.35f
        const val TOUCH_MODE_UNDECIDED = 0
        const val TOUCH_MODE_HORIZONTAL = 1
        const val TOUCH_MODE_VERTICAL = 2
    }
}

private class PlaybackControlRow(
    context: Context,
    private val buttonSize: Int,
    private val transportSpacing: Int
) : ViewGroup(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val size = MeasureSpec.makeMeasureSpec(minOf(buttonSize, width / childCount), MeasureSpec.EXACTLY)
        for (index in 0 until childCount) {
            getChildAt(index).measure(size, size)
        }
        setMeasuredDimension(width, resolveSize(buttonSize, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val halfButton = getChildAt(0).measuredWidth / 2
        val center = width / 2
        val step = minOf(transportSpacing, (width - 2 * halfButton) / 4)
        for (index in 0 until childCount) {
            val child = getChildAt(index)
            val childLeft = when (index) {
                0 -> 0
                childCount - 1 -> width - child.measuredWidth
                else -> center + (index - 2) * step - halfButton
            }
            val childTop = (height - child.measuredHeight) / 2
            child.layout(childLeft, childTop, childLeft + child.measuredWidth, childTop + child.measuredHeight)
        }
    }
}
