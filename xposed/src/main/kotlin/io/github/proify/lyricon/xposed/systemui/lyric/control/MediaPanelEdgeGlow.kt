/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.systemui.lyric.control

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.withSave
import io.github.proify.android.extensions.dp

/** 沿卡片轮廓保留一圈向内衰减的封面色高光。 */
internal class MediaPanelEdgeGlow(private val radius: Float, private var color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val softWidth = 1.6f.dp.toFloat()
    private val rimWidth = .85f.dp.toFloat()
    private var path = Path()
    private var opacity = 255

    fun setColor(color: Int) {
        if (this.color == color) return
        this.color = color
        updateShader()
        invalidateSelf()
    }

    override fun onBoundsChange(bounds: Rect) {
        path = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            G2RoundedCorner.roundRectPath(bounds.width(), bounds.height(), radius).apply {
                offset(bounds.left.toFloat(), bounds.top.toFloat())
            }
        } else {
            Path().apply {
                addRoundRect(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(), radius, radius, Path.Direction.CW)
            }
        }
        updateShader()
    }

    private fun updateShader() {
        if (bounds.isEmpty) return
        val edgeColors = intArrayOf(50, 12, 30)
        for (index in edgeColors.indices) {
            edgeColors[index] = ColorUtils.setAlphaComponent(color, edgeColors[index])
        }
        paint.shader = LinearGradient(
            0f, bounds.top.toFloat(), 0f, bounds.bottom.toFloat(),
            edgeColors, null, Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        canvas.withSave {
            clipPath(path)
            paint.alpha = opacity / 3
            paint.strokeWidth = softWidth
            drawPath(path, paint)
            paint.alpha = opacity
            paint.strokeWidth = rimWidth
            drawPath(path, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        opacity = alpha
        invalidateSelf()
    }

    override fun getAlpha(): Int = opacity

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Pixel format hints are no longer used")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
