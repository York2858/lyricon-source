/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.lyric.view.line

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.Shader
import android.text.TextPaint
import androidx.core.graphics.withSave
import io.github.proify.lyricon.lyric.view.line.effect.LyricEffectEngine
import io.github.proify.lyricon.lyric.view.line.effect.UnitTransform
import io.github.proify.lyricon.lyric.view.line.model.EmphasisGroup
import io.github.proify.lyricon.lyric.view.line.model.LyricModel

internal class TextDrawer(private val effectEngine: LyricEffectEngine) {
    private var cachedComposeShader: ComposeShader? = null
    private var lastComposeBase: Shader? = null
    private var lastComposeMask: Shader? = null
    private val maskMatrix = android.graphics.Matrix()
    private var bgColors = intArrayOf(Color.GRAY)
    private var hlColors = intArrayOf(Color.WHITE)

    val isRainbowBg get() = bgColors.size > 1
    val isRainbowHl get() = hlColors.size > 1

    private val fontMetrics = Paint.FontMetrics()
    private val glyphBounds = Rect()
    private var metricsModel: LyricModel? = null
    private var glyphTop = 0f
    private var glyphBottom = 0f
    private var baselineOffset = 0f

    /** 文本自然高度（descent - ascent），用于计算空间受限时的动画强度。 */
    private var naturalHalfHeight = 0f

    private val bgRainbowCache = RainbowGradientCache()
    private val hlRainbowCache = RainbowGradientCache()
    private var cachedAlphaMaskShader: LinearGradient? = null
    private var cachedSolidShader: LinearGradient? = null
    private var lastSolidWidth = -1f
    private var lastSolidColor = 0

    /** 当前播放时间（毫秒）；由 [WordSyncRenderer] 在 update/seek 时更新，供时间驱动特效使用。 */
    var currentTimeMs: Long = 0

    fun setColors(background: IntArray, highlight: IntArray) {
        if (background.isNotEmpty()) bgColors = background
        if (highlight.isNotEmpty()) hlColors = highlight
    }

    fun updateMetrics(paint: TextPaint, model: LyricModel? = null) {
        metricsModel = model
        paint.getFontMetrics(fontMetrics)
        baselineOffset = -(fontMetrics.descent + fontMetrics.ascent) / 2f
        val text = model?.wordText.orEmpty()
        if (text.isNotEmpty()) paint.getTextBounds(text, 0, text.length, glyphBounds)
        glyphTop = if (text.isNotEmpty()) glyphBounds.top.toFloat() else fontMetrics.ascent
        glyphBottom = if (text.isNotEmpty()) glyphBounds.bottom.toFloat() else fontMetrics.descent
        naturalHalfHeight = VerticalTextSpace.naturalHalfHeight(
            glyphTop, fontMetrics.ascent, fontMetrics.descent, glyphBottom)
    }

    fun clearShaderCache() {
        cachedComposeShader = null
        lastComposeBase = null
        lastComposeMask = null
        bgRainbowCache.clear()
        hlRainbowCache.clear()
        cachedAlphaMaskShader = null
        cachedSolidShader = null
        lastSolidWidth = -1f
    }

    /** 内容水平居中（悬浮窗场景）：仅在整行未溢出时生效 */
    var isCenterAligned: Boolean = false

    fun draw(
        canvas: Canvas,
        model: LyricModel,
        viewWidth: Int,
        viewHeight: Int,
        scrollX: Float,
        isOverflow: Boolean,
        highlightWidth: Float,
        useGradient: Boolean,
        scrollOnly: Boolean,
        charMotionEnabled: Boolean,
        bgPaint: TextPaint,
        hlPaint: TextPaint,
        normPaint: TextPaint
    ) {
        if (metricsModel !== model) updateMetrics(bgPaint, model)
        val originalBgAlpha = bgPaint.alpha
        val originalHlAlpha = hlPaint.alpha
        val y = (viewHeight / 2f) + baselineOffset
        try {
            canvas.withSave {
                val xOffset = when {
                    isOverflow -> scrollX
                    model.isAlignedRight -> viewWidth - model.width
                    isCenterAligned -> (viewWidth - model.width) / 2f
                    else -> 0f
                }
                translate(xOffset, 0f)
                // Keep expanded edge glyphs inside the real viewport, rather than cutting
                // them at the untransformed start/end of the lyric's advance width.
                val visibleLeft = -xOffset
                val visibleRight = viewWidth - xOffset
                val highlightRight = when {
                    highlightWidth >= model.width -> visibleRight
                    useGradient -> highlightWidth * (1f + (hlPaint.textSize * .35f).coerceAtLeast(1f) / model.width)
                    else -> highlightWidth
                }

                if (scrollOnly) {
                    canvas.drawText(model.wordText, 0f, y, normPaint)
                    return@withSave
                }

                if (isRainbowBg) {
                    bgPaint.shader = bgRainbowCache.getOrCreate(model.width, bgColors)
                } else {
                    bgPaint.shader = null
                }

                if (bgPaint.shader != null) bgPaint.alpha = 255
                if (charMotionEnabled) {
                    val bgClipStart = if (useGradient || highlightWidth <= 0f) visibleLeft else highlightRight
                    drawAnimatedUnits(
                        canvas,
                        model,
                        highlightWidth,
                        bgClipStart,
                        visibleRight,
                        viewHeight,
                        y,
                        bgPaint,
                        renderGlow = true
                    )
                } else if (!useGradient) {
                    canvas.withSave {
                        canvas.clipRect(highlightRight, 0f, visibleRight, viewHeight.toFloat())
                        canvas.drawText(model.wordText, 0f, y, bgPaint)
                    }
                } else {
                    canvas.drawText(model.wordText, 0f, y, bgPaint)
                }

                if (highlightWidth > 0f && model.width > 0f) {
                    canvas.withSave {
                        canvas.clipRect(visibleLeft, 0f, highlightRight, viewHeight.toFloat())

                        if (useGradient) {
                            val baseShader = if (isRainbowHl) {
                                hlRainbowCache.getOrCreate(model.width, hlColors)
                            } else {
                                getOrCreateSolidGradientShader(model.width, hlPaint.color)
                            }
                            val maskShader = getOrCreateAlphaMaskShader(model.width, highlightWidth, hlPaint.textSize)
                            hlPaint.shader = maskedShader(baseShader, maskShader)
                        } else {
                            if (isRainbowHl) {
                                hlPaint.shader = hlRainbowCache.getOrCreate(model.width, hlColors)
                            } else {
                                hlPaint.shader = null
                            }
                        }
                        if (hlPaint.shader != null) hlPaint.alpha = 255
                        if (charMotionEnabled) {
                            // 渐变模式下背景 pass 已完整绘制辉光，高亮 pass 关闭辉光以
                            // 减半 shadowLayer 绘制开销（视觉一致：光晕不受高亮裁剪）。
                            drawAnimatedUnits(
                                canvas,
                                model,
                                highlightWidth,
                                visibleLeft,
                                highlightRight,
                                viewHeight,
                                y,
                                hlPaint,
                                renderGlow = !useGradient
                            )
                        } else {
                            canvas.drawText(model.wordText, 0f, y, hlPaint)
                        }
                    }
                }
            }
        } finally {
            bgPaint.alpha = originalBgAlpha
            hlPaint.alpha = originalHlAlpha
        }
    }

    /**
     * 逐单元绘制：每个单元经 [LyricEffectEngine] 求变换后绘制。
     *
     * 为降低 RenderThread 负载，把「位移变换（dx/dy）相同、水平连续、完全落在裁剪区内」的
     * 相邻单元合并为一次 clip + 一次 drawText；带非平凡变换（透明度/缩放）或被裁剪边界
     * 穿过的单元单独绘制，保证与逐单元绘制完全一致。
     *
     * @param clipStart 裁剪区左边界（含）
     * @param clipEnd 裁剪区右边界（不含）
     * @param renderGlow 是否渲染辉光（阴影开销大，仅在需要的 pass 开启）
     */
    private fun drawAnimatedUnits(
        canvas: Canvas,
        model: LyricModel,
        highlightWidth: Float,
        clipStart: Float,
        clipEnd: Float,
        viewHeight: Int,
        baselineY: Float,
        paint: TextPaint,
        renderGlow: Boolean
    ) {
        effectEngine.beginFrame(
            model.width, highlightWidth, paint.textSize, currentTimeMs,
            computeStrength(paint.textSize, viewHeight)
        )

        var segTextStart = 0
        var segTextEnd = 0
        var segX0 = 0f
        var segX1 = 0f
        var segDx = 0f
        var segDy = 0f
        var hasSegment = false

        fun flush() {
            if (!hasSegment) return
            hasSegment = false
            canvas.withSave {
                // 合并段整体带位移（dx/dy），裁剪区按位移后的范围与 pass 边界相交，
                // 避免位移字形被原始边界切边。
                val left = (segX0 + segDx).coerceAtLeast(clipStart)
                val right = (segX1 + segDx).coerceAtMost(clipEnd)
                if (left < right) {
                    clipRect(left, 0f, right, viewHeight.toFloat())
                    drawText(model.wordText, segTextStart, segTextEnd, segX0 + segDx, baselineY + segDy, paint)
                }
            }
        }

        // Transform before culling: scaled or shifted glyphs can enter the visible region.
        fun addUnit(
            textStart: Int,
            textLength: Int,
            x0: Float,
            x1: Float,
            isCjk: Boolean,
            beginMs: Long,
            endMs: Long,
            emphasisGroup: EmphasisGroup?,
            emphasisCharIndex: Int
        ): Boolean {
            val transform = effectEngine.prepareUnit(
                textStart, textLength, x0, x1, isCjk, beginMs, endMs,
                emphasisGroup, emphasisCharIndex
            )
            val overflow = ((x1 - x0) * (transform.scale - 1f) / 2f).coerceAtLeast(0f) +
                    if (renderGlow) transform.glowRadius else 0f
            if (x0 + transform.dx - overflow >= clipEnd || x1 + transform.dx + overflow <= clipStart) {
                flush()
                return true
            }
            val visibleLeft = x0.coerceAtLeast(clipStart)
            val visibleRight = x1.coerceAtMost(clipEnd)
            val fullyVisible = visibleLeft == x0 && visibleRight == x1
            val segmentable = transform.alpha == 1f && transform.scale == 1f &&
                    transform.glowRadius == 0f
            if (!fullyVisible || !segmentable) {
                flush()
                drawUnit(
                    canvas, model.wordText, textStart, textLength, x0, x1,
                    clipStart, clipEnd, viewHeight, baselineY, paint, transform,
                    renderGlow
                )
                return true
            }
            if (hasSegment && textStart == segTextEnd && transform.dx == segDx && transform.dy == segDy && x0 == segX1) {
                segTextEnd = textStart + textLength
                segX1 = x1
            } else {
                flush()
                hasSegment = true
                segTextStart = textStart
                segTextEnd = textStart + textLength
                segX0 = x0
                segX1 = x1
                segDx = transform.dx
                segDy = transform.dy
            }
            return true
        }

        outer@ for (word in model.words) {
            val isCjk = word.isCjk
            val group = word.emphasisGroup
            if (isCjk || group != null) {
                // 逐字绘制：CJK 词固有策略；参与强调辉光的非 CJK 词也逐字（含错峰）。
                // 空白字符不参与错峰计数（源项目仅对 trim 后的字符建动画元素）。
                var animCharIndex = 0
                for (i in word.chars.indices) {
                    val isSpace = word.chars[i].isWhitespace()
                    val charGroup = if (isSpace) null else group
                    val charGroupIndex = word.emphasisCharOffset + (if (isSpace) 0 else animCharIndex)
                    if (!isSpace) animCharIndex++
                    if (!addUnit(
                            word.textOffset + i, 1,
                            word.charStartPositions[i], word.charEndPositions[i],
                            isCjk, word.begin, word.end,
                            charGroup, charGroupIndex
                        )
                    ) break@outer
                }
            } else {
                if (!addUnit(
                        word.textOffset, word.text.length,
                        word.startPosition, word.endPosition,
                        isCjk, word.begin, word.end, null, 0
                    )
                ) break@outer
            }
        }
        flush()
    }

    /**
     * 计算空间受限时的动画强度。
     *
     * 视图高度不足「完整动画所需高度」（文本自然高度 + 上浮余量 + 缩放溢出）时，
     * 按实际剩余空间收缩特效幅度，避免字形被挤出视图边界；
     * 高度充足时保持全强度，动画与 [io.github.proify.lyricon.lyric.view.line.LyricLineView]
     * 预留的动画高度对应。
     */
    private fun computeStrength(textSize: Float, viewHeight: Int): Float {
        val motion = VerticalTextSpace.motionHalfHeight(glyphTop, glyphBottom,
            textSize, effectEngine.maximumWaveLift, effectEngine.hasEmphasis)
        return VerticalTextSpace.strength(viewHeight, naturalHalfHeight, motion)
    }

    /**
     * 单个单元（或被裁剪边界截断的单元）带完整变换绘制：clip → scale → alpha → drawText。
     * 辉光单元左右扩展裁剪区以容纳光晕，并通过 shadowLayer 渲染白色辉光。
     *
     * 裁剪区按**变换后**的字形范围与 pass 边界（[clipStart], [clipEnd]）相交：
     * 缩放（围绕字符中心放大）与水平位移会改变字形实际范围，若仍按原始
     * [x0, x1] 裁剪，放大/位移的字形会被切边，呈现异常变形。
     *
     * @param renderGlow 是否渲染辉光；false 时忽略 [UnitTransform.glowRadius]（如渐变模式下
     * 高亮 pass 的重复辉光），节省每字一次带阴影的 drawText。
     */
    private fun drawUnit(
        canvas: Canvas,
        wordText: String,
        textStart: Int,
        textLength: Int,
        x0: Float,
        x1: Float,
        clipStart: Float,
        clipEnd: Float,
        viewHeight: Int,
        baselineY: Float,
        paint: TextPaint,
        transform: UnitTransform,
        renderGlow: Boolean
    ) {
        val drawX = x0 + transform.dx
        val drawY = baselineY + transform.dy
        val glow = if (renderGlow) transform.glowRadius else 0f

        // 缩放围绕字符中心对称放大：每侧溢出 (scale - 1) * 字宽 / 2。
        val scaleOverflow = if (transform.scale > 1f) (x1 - x0) * (transform.scale - 1f) / 2f else 0f
        val left = (x0 + transform.dx - scaleOverflow).coerceAtLeast(clipStart)
        val right = (x1 + transform.dx + scaleOverflow).coerceAtMost(clipEnd)

        canvas.withSave {
            clipRect((left - glow).coerceAtLeast(clipStart), 0f,
                (right + glow).coerceAtMost(clipEnd), viewHeight.toFloat())
            if (transform.scale != 1f) {
                // 围绕「位移后的字符中心」缩放：与源项目「scale 后整体平移」语义一致，
                // 位移不被缩放放大。
                val centerX = (x0 + x1) / 2f
                scale(transform.scale, transform.scale, centerX + transform.dx, drawY)
            }
            val previousAlpha = paint.alpha
            if (transform.alpha != 1f) {
                paint.alpha = (previousAlpha * transform.alpha).toInt()
            }
            var shadowApplied = false
            try {
                if (glow > 0f) {
                    paint.setShadowLayer(
                        glow, 0f, 0f,
                        Color.argb(glowAlphaByte(transform.glowAlpha), 255, 255, 255)
                    )
                    shadowApplied = true
                }
                drawText(wordText, textStart, textStart + textLength, drawX, drawY, paint)
            } finally {
                if (shadowApplied) paint.clearShadowLayer()
                paint.alpha = previousAlpha
            }
        }
    }

    private val still = UnitTransform()

    fun drawRuby(
        canvas: Canvas, pair: RubyPair, view: LyricLineView, bg: TextPaint, hl: TextPaint,
        normal: TextPaint, gradient: Boolean
    ) {
        val base = pair.base
        val reading = view === pair.reading
        val layout = pair.layout
        val time = base.rubyTime
        val offset = pair.offset(view.width)
        val height = view.height
        val y = view.inkBaseline
        val width = layout.width
        if (width <= 0f) return
        // Upper ruby has a fixed baseline. Only the main ink receives lift and emphasis.
        val motion = !reading && base.isWordCharMotionEnabled && !base.isScrollOnly
        val engine = base.effectEngine
        val feather = if (gradient) ((base.textPaint.descent() - base.textPaint.ascent()) * .5f).coerceAtLeast(1f) else 0f
        val center = layout.sweepCenter(time, feather)
        if (motion) engine.beginFrame(width, layout.cursor(time), layout.baseSize, time, 1f)
        val left = -offset
        val right = view.width - offset
        bg.shader = if (isRainbowBg) bgRainbowCache.getOrCreate(width, bgColors) else null
        val foreground = if (isRainbowHl) hlRainbowCache.getOrCreate(width, hlColors) else null
        canvas.withSave {
            translate(offset, 0f)
            for (cell in layout.cells) {
                if (cell.right < left - layout.baseSize || cell.left > right + layout.baseSize) continue
                val column = cell.column
                val text = if (reading) cell.reading else column.text
                val x = if (reading) cell.readingX else cell.baseX
                val advance = if (reading) cell.readingWidth else cell.baseWidth
                if (advance <= 0f) continue
                if (view.isScrollOnly) {
                    drawText(text, x, y, normal)
                    continue
                }
                val word = base.model.words.getOrNull(column.wordIndex)
                val transform = if (motion && word != null) engine.prepareUnit(
                    word.textOffset, column.text.length, cell.baseX, cell.baseX + cell.baseWidth,
                    word.isCjk, column.begin, column.end,
                    word.emphasisGroup?.takeIf { column.text == word.text }, word.emphasisCharOffset
                ) else still
                val maskCenter = cell.left + center - cell.distanceBefore
                val edge = maskCenter + feather / 2f
                val bgStart = if (gradient) left else maxOf(left, edge)
                if (bgStart < right) drawUnit(canvas, text, 0, text.length, x, x + advance,
                    bgStart, right, height, y, bg, transform, true)
                if (edge <= left || edge < x - layout.baseSize) continue
                hl.shader = foreground
                if (gradient && maskCenter - feather / 2f < x + advance + layout.baseSize) {
                    val color = foreground ?: getOrCreateSolidGradientShader(width, hl.color)
                    hl.shader = maskedShader(color, alphaMask(feather, edge))
                }
                drawUnit(canvas, text, 0, text.length, x, x + advance,
                    left, minOf(edge, right), height, y, hl, transform, !gradient)
            }
        }
        hl.shader = null
    }

    private fun maskedShader(color: Shader, mask: Shader): Shader {
        if (lastComposeBase !== color || lastComposeMask !== mask) {
            cachedComposeShader = ComposeShader(color, mask, PorterDuff.Mode.DST_IN)
            lastComposeBase = color
            lastComposeMask = mask
        }
        return checkNotNull(cachedComposeShader)
    }

    private fun alphaMask(feather: Float, edge: Float): Shader {
        val mask = cachedAlphaMaskShader ?: LinearGradient(
            0f, 0f, 1f, 0f, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP
        ).also { cachedAlphaMaskShader = it }
        maskMatrix.setScale(feather, 1f)
        maskMatrix.postTranslate(edge - feather, 0f)
        mask.setLocalMatrix(maskMatrix)
        return mask
    }

    private fun getOrCreateAlphaMaskShader(totalWidth: Float, highlightWidth: Float, em: Float): Shader {
        val feather = (em * .35f).coerceAtLeast(1f)
        return alphaMask(feather, highlightWidth * (1f + feather / totalWidth))
    }

    private fun getOrCreateSolidGradientShader(width: Float, color: Int): Shader {
        if (cachedSolidShader == null || lastSolidWidth != width || lastSolidColor != color) {
            cachedSolidShader = LinearGradient(
                0f, 0f, width, 0f,
                color, color,
                Shader.TileMode.CLAMP
            )
            lastSolidWidth = width
            lastSolidColor = color
        }
        return cachedSolidShader!!
    }

}
