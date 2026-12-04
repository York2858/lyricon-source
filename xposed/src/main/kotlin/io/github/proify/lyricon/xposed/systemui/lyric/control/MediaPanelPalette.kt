/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.systemui.lyric.control

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import io.github.proify.lyricon.app.activity.lyric.immersive.halcyon.representativeCoverColor
import kotlin.math.abs

internal data class MediaPanelPalette(val fill: Int, val tip: Int, val glow: Int) {
    val glassTop: Int get() = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(0xFF030506.toInt(), fill, .015f), 250)
    val glassBottom: Int get() = ColorUtils.setAlphaComponent(ColorUtils.blendARGB(0xFF08080A.toInt(), fill, .10f), 156)

    companion object {
        val Default = MediaPanelPalette(0xFFB5C4FF.toInt(), Color.WHITE, 0xFFA0B3FF.toInt())

        // 采样色用于拟合各色相的粉彩亮度与饱和度，色相仍取自当前封面。
        private val sampledTones = listOf(
            Tone(-136f, .29f, 1f),
            Tone(3f, .20f, 1f),
            Tone(7f, .22f, 1f),
            Tone(20f, .44f, 1f),
            Tone(48f, .29f, .89f),
            Tone(150f, .31f, .93f),
            Tone(224f, .29f, 1f),
            Tone(363f, .20f, 1f)
        )

        fun from(bitmap: Bitmap?): MediaPanelPalette {
            val seed = representativeCoverColor(bitmap) ?: return Default
            val hsv = FloatArray(3)
            Color.colorToHSV(seed, hsv)
            if (hsv[1] < .12f) return Default

            val hue = hsv[0]
            val upper = sampledTones.indexOfFirst { it.hue > hue }
            val start = sampledTones[upper - 1]
            val end = sampledTones[upper]
            val amount = (hue - start.hue) / (end.hue - start.hue)
            hsv[1] = start.saturation + (end.saturation - start.saturation) * amount
            hsv[2] = start.value + (end.value - start.value) * amount
            val fill = Color.HSVToColor(hsv)

            val warmth = (1f - abs(hue - 29f) / 63f).coerceIn(0f, 1f)
            val tip = ColorUtils.blendARGB(Color.WHITE, fill, .20f * warmth)
            hsv[1] += .08f + .03f * warmth
            hsv[2] = 1f
            return MediaPanelPalette(fill, tip, Color.HSVToColor(hsv))
        }

        private data class Tone(val hue: Float, val saturation: Float, val value: Float)
    }
}
