/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.lyric.view

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.view.Gravity
import android.view.View
import io.github.proify.lyricon.lyric.model.LyricWord
import io.github.proify.lyricon.lyric.view.line.lineOrigin
import io.github.proify.lyricon.lyric.view.line.RubyAlignment
import io.github.proify.lyricon.lyric.view.line.RubyColumn
import io.github.proify.lyricon.lyric.view.line.RubyLayout
import io.github.proify.lyricon.lyric.view.line.RubyPair
import kotlin.math.roundToInt
import android.widget.LinearLayout
import androidx.core.graphics.withScale
import androidx.core.view.forEach
import io.github.proify.lyricon.lyric.model.interfaces.IRichLyricLine
import io.github.proify.lyricon.lyric.view.line.LyricLineView
import kotlin.math.ceil

@SuppressLint("ViewConstructor")
class RichLyricLineView(
    context: Context,
    var displayTranslation: Boolean = true,
    var enableRelativeProgress: Boolean = false,
    var enableRelativeProgressHighlight: Boolean = false,
    var displayRoma: Boolean = true
) : LinearLayout(context), UpdatableColor {

    val main = LyricLineView(context)
    val secondary = LyricLineView(context).apply { visibleIfChanged = false }
    val tertiary = LyricLineView(context).apply { visibleIfChanged = false }

    /** 设置主/副/第三行内容是否水平居中（悬浮窗场景） */
    fun setCenterAligned(center: Boolean) {
        main.isCenterAligned = center
        secondary.isCenterAligned = center
        tertiary.isCenterAligned = center
        requestLayout()
    }

    var alwaysShowSecondary = false
    var alwaysShowTertiary = false

    var renderScale = 1.0f
        private set

    private var fittedRenderScale = 1f

    private val assembler = LyricLineAssembler(
        displayTranslation, displayRoma,
        enableRelativeProgress, enableRelativeProgressHighlight
    )

    private var animationTransition = false
    private var pendingLine: IRichLyricLine? = null
    private var pendingPosition: Long? = null
    private var requestMarquee = false

    var rawLine: IRichLyricLine? = null

    var line: IRichLyricLine?
        get() = rawLine
        set(value) {
            rawLine = value
            requestMarquee = false
            if (animationTransition) {
                pendingLine = value
            } else {
                refreshLines()
            }
        }

    init {
        orientation = VERTICAL
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        addView(main, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(secondary, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(tertiary, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        updateLayoutTransitionX()
    }

    fun reset() {
        line = null
        renderScale = 1.0f
        animationTransition = false
        pendingLine = null
        pendingPosition = null
        alwaysShowSecondary = false
        alwaysShowTertiary = false
        refreshLines()
    }

    fun beginAnimationTransition() {
        animationTransition = true
    }

    fun endAnimationTransition() {
        animationTransition = false
        if (pendingLine != null) {
            refreshLines()
            pendingPosition?.let { setPosition(it) }
        }
        pendingLine = null
        pendingPosition = null
    }

    fun setTransitionConfig(config: String?) {
        updateLayoutTransitionX(config)
    }

    fun notifyLineChanged() = refreshLines()

    fun seekTo(position: Long) {
        if (animationTransition) {
            pendingPosition = position; return
        }
        main.seekTo(position)
        secondary.seekTo(position)
        tertiary.seekTo(position)
    }

    fun setPosition(position: Long) {
        if (animationTransition) {
            pendingPosition = position; return
        }
        main.updatePosition(position)
        secondary.updatePosition(position)
        tertiary.updatePosition(position)
    }

    /** 同步播放器暂停状态到主/副/第三行。 */
    fun setPlaybackPaused(paused: Boolean) {
        main.playbackPaused = paused
        secondary.playbackPaused = paused
        tertiary.playbackPaused = paused
    }

    fun requestStartMarquee() {
        requestMarquee = true
        main.requestScroll()
        secondary.requestScroll()
        tertiary.requestScroll()
    }

    private var normalMotion = WordMotion()
    private var secondarySize = 0f
    private var columns: List<RubyColumn>? = null

    private fun updateReadingLayout() {
        val reading = secondary.model.metadata?.getBoolean("roma") == true
        val first = if (reading) secondary else main
        if (getChildAt(0) !== first) {
            bringChildToFront(if (reading) main else secondary)
            bringChildToFront(tertiary)
        }
        secondary.alpha = if (reading) .78f else 1f
        if (secondarySize > 0f) {
            val size = if (reading) main.textSize * .5f else secondarySize
            secondary.setTextSize(size)
        }
    }

    fun setStyle(style: LyricViewStyle) {
        secondarySize = style.secondary.size
        val layoutChanged = assembler.layout != style.auxiliaryLayout
            || assembler.translationAnimation != style.translationAnimation
        main.translationHighlight = style.translationHighlight
        secondary.translationHighlight = style.translationHighlight
        tertiary.translationHighlight = style.translationHighlight
        normalMotion = style.wordMotion
        assembler.translationAnimation = style.translationAnimation
        assembler.layout = style.auxiliaryLayout
        assembler.updateFlags(
            displayTranslation, displayRoma,
            style.primary.relativeProgress, style.primary.relativeHighlight
        )
        enableRelativeProgress = style.primary.relativeProgress
        enableRelativeProgressHighlight = style.primary.relativeHighlight

        applyLineStyle(
            main,
            style.primary,
            style.highlight,
            style.marquee,
            style.gradient,
            style.fadingEdge,
            style.wordMotion
        )
        applyLineStyle(
            secondary,
            style.secondary,
            style.highlight,
            style.marquee,
            style.gradient,
            style.fadingEdge,
            style.wordMotion
        )
        applyLineStyle(
            tertiary,
            style.secondary,
            style.highlight,
            style.marquee,
            style.gradient,
            style.fadingEdge,
            style.wordMotion
        )
        if (layoutChanged) refreshLines() else updateTranslationMotion()
        updateReadingLayout()
    }

    override fun updateColor(primary: IntArray, background: IntArray, highlight: IntArray) {
        forEach { if (it is UpdatableColor) it.updateColor(primary, background, highlight) }
    }

    fun setMainLyricPlayListener(listener: LyricPlayListener?) {
        main.playListener = listener
    }

    fun setSecondaryLyricPlayListener(listener: LyricPlayListener?) {
        secondary.playListener = listener
    }

    fun setTertiaryLyricPlayListener(listener: LyricPlayListener?) {
        tertiary.playListener = listener
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val width = MeasureSpec.getSize(wSpec)
        val widthMode = MeasureSpec.getMode(wSpec)
        val unlimitedHeight = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val reading = secondary.visibility != View.GONE && secondary.model.metadata?.getBoolean("roma") == true
        if (reading) secondary.setTextSize(main.textSize * .5f)
        val pair = if (reading) columns?.let {
            main.rubyPair?.takeIf { pair -> pair.matchesFonts() }
                ?: RubyPair(RubyLayout(it, main.textSize, main.textPaint::measureText, secondary.textPaint::measureText),
                    main, secondary)
        } else null
        main.rubyPair = pair
        secondary.rubyPair = pair
        val params = secondary.layoutParams as LayoutParams
        params.bottomMargin = 0
        fun measureContent(scale: Float) {
            val logicalWidth = if (scale > 0f) ceil(width / scale).toInt() else width
            super.onMeasure(MeasureSpec.makeMeasureSpec(logicalWidth, widthMode), unlimitedHeight)
        }

        // LinearLayout normally spends the height on the first row and gives the
        // translation only what remains. Measure every row at its full animated
        // height first, then fit the complete stack into the status bar together.
        measureContent(renderScale)
        if (reading) {
            // LyricKt stacks two includePad=false layouts. Overlap only the reserved
            // animation space, keeping the ruby descent exactly above the base ascent.
            val baselineGap = secondary.textPaint.fontMetricsInt.descent - main.textPaint.fontMetricsInt.ascent
            params.bottomMargin = (baselineGap - (secondary.measuredHeight - secondary.inkBaseline + main.inkBaseline)).roundToInt()
            if (params.bottomMargin != 0) measureContent(renderScale)
        }
        val contentHeight = measuredHeight
        val desiredHeight = maxOf(contentHeight, ceil(contentHeight * renderScale).toInt())
        val height = resolveSize(desiredHeight, hSpec)
        fittedRenderScale = LyricHeightFit.scale(contentHeight, height, renderScale)
        if (fittedRenderScale != renderScale) measureContent(fittedRenderScale)
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        secondary.translationX = 0f
        if (main.rubyPair != null || secondary.model.metadata?.getBoolean("roma") != true || main.isOverflow || secondary.isOverflow) return
        // Anchor the reading to the spoken text, excluding surrounding quotes and symbols.
        fun LyricLineView.contentCenter(): Float {
            val value = if (isWordSync) model.wordText else model.text
            var start = 0
            var end = value.length
            fun spoken(cp: Int) = Character.isLetterOrDigit(cp) ||
                Character.getType(cp).toByte() in Character.NON_SPACING_MARK..Character.COMBINING_SPACING_MARK
            while (start < end && !spoken(value.codePointAt(start))) start += Character.charCount(value.codePointAt(start))
            while (end > start && !spoken(value.codePointBefore(end))) end -= Character.charCount(value.codePointBefore(end))
            if (start == end) return lineWidth / 2f
            return (textPaint.measureText(value, 0, start) + textPaint.measureText(value, 0, end)) / 2f
        }
        fun LyricLineView.origin() = lineOrigin(width - lineWidth, model.isAlignedRight, isCenterAligned)
        val target = main.origin() + main.contentCenter() - secondary.contentCenter()
        secondary.translationX = target.coerceIn(0f, (secondary.width - secondary.lineWidth).coerceAtLeast(0f)) -
            secondary.origin()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (fittedRenderScale != 1.0f) {
            canvas.withScale(fittedRenderScale, fittedRenderScale, 0f, height / 2f) {
                super.dispatchDraw(this)
            }
        } else {
            super.dispatchDraw(canvas)
        }
    }

    fun setRenderScale(scale: Float) {
        if (renderScale != scale) {
            renderScale = scale
            requestLayout()
            invalidate()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        reset()
    }

    private var oldLine: IRichLyricLine? = null

    private fun updateTranslationMotion() {
        val translationMotion = normalMotion.copy(enabled = assembler.translationAnimation)
        fun applyMotion(row: LyricLineView) {
            row.wordMotion = if (row.model.metadata?.getBoolean("translation") == true) translationMotion else normalMotion
        }
        applyMotion(main)
        applyMotion(secondary)
        applyMotion(tertiary)
    }

    private fun refreshLines() {
        assembler.updateFlags(
            displayTranslation, displayRoma,
            enableRelativeProgress, enableRelativeProgressHighlight
        )
        if (oldLine === line && line.isTitleLine()) return
        oldLine = line

        val mainResult = assembler.buildMain(line)
        val secResult = assembler.buildSecondary(line)
        main.rubyPair = null
        secondary.rubyPair = null
        val base = mainResult.line
        val source = line
        columns = if (source != null && secResult.line.metadata?.getBoolean("roma") == true) {
            val words = base.words?.takeIf { it.isNotEmpty() }
                ?: listOf(LyricWord(begin = base.begin, end = base.end, text = base.text))
            val timed = source.secondaryWords?.takeIf { source.secondary?.trim() == source.roma?.trim() }
            RubyAlignment.plan(words, source.roma.orEmpty(), timed)?.also { base.words = words }
        } else null
        main.setLyric(base)
        main.isScrollOnly = mainResult.isScrollOnly || (columns != null && source?.words.isNullOrEmpty() && !enableRelativeProgress)

        alwaysShowSecondary = secResult.alwaysShow
        secondary.visibleIfChanged = secResult.alwaysShow
        secondary.setLyric(secResult.line)
        updateReadingLayout()
        secondary.isScrollOnly = secResult.isScrollOnly

        val terResult = assembler.buildTertiary(line)
        alwaysShowTertiary = terResult.alwaysShow
        tertiary.visibleIfChanged = terResult.alwaysShow
        tertiary.setLyric(terResult.line)
        tertiary.isScrollOnly = false
        updateTranslationMotion()

        if (requestMarquee) requestStartMarquee()
    }

    private fun applyLineStyle(
        view: LyricLineView, text: TextLook, highlight: Highlight,
        marquee: Marquee, gradient: Boolean, fadingEdge: Int, wordMotion: WordMotion
    ) {
        view.wordMotion = wordMotion
        view.configureWith(text, highlight, marquee, gradient, fadingEdge)
    }

    private fun updateLayoutTransitionX(config: String? = LayoutTransitionX.TRANSITION_CONFIG_SMOOTH) {
        layoutTransition = LayoutTransitionX(config).apply { setAnimateParentHierarchy(true) }
    }
}
