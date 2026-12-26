package io.github.proify.lyricon.statusbarlyric

import io.github.proify.lyricon.lyric.style.TextStyle
import org.junit.Assert.*
import org.junit.Test

class TranslationPaletteTest {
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
