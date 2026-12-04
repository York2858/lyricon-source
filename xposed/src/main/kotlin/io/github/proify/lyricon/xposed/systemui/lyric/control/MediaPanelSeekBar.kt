/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.systemui.lyric.control

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.view.animation.OvershootInterpolator
import android.widget.SeekBar
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.withSave
import io.github.proify.android.extensions.dp

internal class MediaPanelSeekBar(context: Context) : SeekBar(context) {
    private val trackRadius = 4.2f.dp / 2f
    private val glowHalfWidth = 53.dp / 2f
    private val glowHalfHeight = 14.dp / 2f
    private val glowOffset = 17.dp.toFloat()
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(46, 255, 255, 255) }
    private val fillMatrix = Matrix()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // 拖动时填充直接跟手，光晕从当前绘制位置追赶新目标。
    private var glowProgress = 0f
    private val glowAnimator = ValueAnimator().apply {
        duration = 360L
        interpolator = OvershootInterpolator(.65f)
        addUpdateListener {
            glowProgress = it.animatedValue as Float
            invalidate()
        }
    }

    init {
        progressDrawable = null
        thumb = null
        thumbOffset = 0
        background = null
        setPalette(MediaPanelPalette.Default)
    }

    fun setPalette(palette: MediaPanelPalette) {
        // 保留采样得到的渐变曲线，靠近轨道末端时亮度上升得更快。
        val fillBlends = floatArrayOf(0f, 0f, .027f, .108f, .405f, .743f, .986f, 1f)
        val fillColors = IntArray(fillBlends.size) { ColorUtils.blendARGB(palette.fill, palette.tip, fillBlends[it]) }
        fillPaint.shader = LinearGradient(
            0f, 0f, 1f, 0f, fillColors,
            floatArrayOf(0f, .68f, .707f, .773f, .839f, .906f, .972f, 1f), Shader.TileMode.CLAMP
        )

        val glowColors = intArrayOf(208, 163, 77, 0)
        for (index in glowColors.indices) {
            glowColors[index] = ColorUtils.setAlphaComponent(palette.glow, glowColors[index])
        }
        glowPaint.shader = RadialGradient(
            0f, 0f, 1f, glowColors, floatArrayOf(0f, .35f, .68f, 1f), Shader.TileMode.CLAMP
        )
        invalidate()
    }

    fun updateTrail(animate: Boolean = true) {
        val target = progressFraction()
        glowAnimator.cancel()
        if (animate && target > 0f && target != glowProgress && isAttachedToWindow) {
            glowAnimator.setFloatValues(glowProgress, target)
            glowAnimator.start()
        } else {
            glowProgress = target
        }
        invalidate()
    }

    override fun onDetachedFromWindow() {
        glowAnimator.cancel()
        glowProgress = progressFraction()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val left = paddingLeft.toFloat()
        val right = (width - paddingRight).toFloat()
        if (right <= left) return

        val centerY = (height + paddingTop - paddingBottom) / 2f
        val top = centerY - trackRadius
        val bottom = centerY + trackRadius
        canvas.drawRoundRect(left, top, right, bottom, trackRadius, trackRadius, trackPaint)

        val trackWidth = right - left
        val fillWidth = trackWidth * progressFraction()
        if (fillWidth <= 0f) return

        val glowX = (left + trackWidth * glowProgress - glowOffset).coerceIn(left, right)
        glowPaint.alpha = (255 * (fillWidth / glowOffset).coerceAtMost(1f)).toInt()
        canvas.withSave {
            clipRect(left, 0f, right, height.toFloat())
            translate(glowX, centerY)
            scale(glowHalfWidth, glowHalfHeight)
            drawCircle(0f, 0f, 1f, glowPaint)
        }

        fillMatrix.setScale(fillWidth, 1f)
        fillMatrix.postTranslate(left, 0f)
        fillPaint.shader?.setLocalMatrix(fillMatrix)
        val fillRadius = minOf(trackRadius, fillWidth / 2f)
        canvas.drawRoundRect(left, top, left + fillWidth, bottom, fillRadius, fillRadius, fillPaint)
    }

    private fun progressFraction(): Float = progress / max.coerceAtLeast(1).toFloat()

}
