package io.github.proify.lyricon.statusbarlyric

import android.content.SharedPreferences
import io.github.proify.lyricon.lyric.style.PackageStyle
import io.github.proify.lyricon.lyric.style.TextStyle
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class TranslationPaletteTest {
    @Test fun floatingPaletteUsesOnlyAnExplicitFloatingOptOut() {
        val flags = mutableMapOf(
            "lyric_style_text_enable_rainbow_color" to true,
            "lyric_style_text_enable_rainbow_color_secondary" to false
        )
        val prefs = Proxy.newProxyInstance(SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "getBoolean" -> flags[args!![0]] ?: args[1]
                "getString", "getFloat", "getInt", "getLong", "getStringSet" -> args!![1]
                "contains" -> flags.containsKey(args!![0])
                "getAll" -> flags
                else -> error(method.name)
            }
        } as SharedPreferences
        val style = PackageStyle()
        style.loadFloating(prefs)
        assertTrue(style.text.enableRainbowColorForSecondary)
        flags[TextStyle.KEY_FLOATING_SECONDARY_RAINBOW] = false
        style.loadFloating(prefs)
        assertFalse(style.text.enableRainbowColorForSecondary)
        flags[TextStyle.KEY_FLOATING_SECONDARY_RAINBOW] = true
        style.loadFloating(prefs)
        assertTrue(style.text.enableRainbowColorForSecondary)
        style.load(prefs)
        assertFalse(style.text.enableRainbowColorForSecondary)
    }

    @Test fun rainbowTranslationsUseColorBeforeAndAfterTheSweep() {
        assertTrue(TextStyle.Defaults.ENABLE_RAINBOW_COLOR_FOR_SECONDARY)
        for (light in listOf(false, true)) {
            val colors = RainbowPalette.resolve(light, null)
            val dim = intArrayOf(0x55000000)
            val bright = intArrayOf(-1)
            val animated = colors.translationHighlight(true, dim, bright)
            assertTrue(colors.normal.size > 1)
            assertTrue(animated.background.size > 1)
            assertArrayEquals(colors.normal, animated.foreground)
            assertArrayEquals(colors.normal.map { it and 0xffffff }.toIntArray(),
                animated.background.map { it and 0xffffff }.toIntArray())
            val plain = colors.translationHighlight(false, dim, bright)
            assertArrayEquals(dim, plain.background)
            assertArrayEquals(bright, plain.foreground)
        }
    }
}
