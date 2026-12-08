package io.github.proify.lyricon.xposed.systemui.lyric

import org.junit.Assert.assertEquals
import org.junit.Test

class FavoriteVoiceAnnouncerTest {

    @Test
    fun `resolveSpeakText trims custom strings and falls back when blank`() {
        assertEquals(
            "收藏好啦",
            FavoriteVoiceAnnouncer.resolveSpeakText(
                favorite = true,
                addedText = "  收藏好啦  ",
                removedText = "移出喜爱",
            ),
        )
        assertEquals(
            "移出喜爱",
            FavoriteVoiceAnnouncer.resolveSpeakText(
                favorite = false,
                addedText = "收藏好啦",
                removedText = "  移出喜爱 ",
            ),
        )
        assertEquals(
            "已收藏",
            FavoriteVoiceAnnouncer.resolveSpeakText(
                favorite = true,
                addedText = "   ",
                removedText = "",
            ),
        )
        assertEquals(
            "已取消收藏",
            FavoriteVoiceAnnouncer.resolveSpeakText(
                favorite = false,
                addedText = "",
                removedText = "\t",
            ),
        )
    }

    @Test
    fun `resolveSpeakVolume clamps percentage to unit range`() {
        assertEquals(0.0f, FavoriteVoiceAnnouncer.resolveSpeakVolume(-10), 0.0001f)
        assertEquals(0.0f, FavoriteVoiceAnnouncer.resolveSpeakVolume(0), 0.0001f)
        assertEquals(0.45f, FavoriteVoiceAnnouncer.resolveSpeakVolume(45), 0.0001f)
        assertEquals(1.0f, FavoriteVoiceAnnouncer.resolveSpeakVolume(100), 0.0001f)
        assertEquals(1.0f, FavoriteVoiceAnnouncer.resolveSpeakVolume(150), 0.0001f)
    }
}
