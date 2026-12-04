package io.github.proify.lyricon.xposed.systemui.lyric.control

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.proify.lyricon.xposed.systemui.util.MediaTrackMeta
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class MediaPanelTestActivity : Activity()

class MediaPanelSurfaceTest {
    @Test fun headerProgressAndAllBackgroundModesWorkInsideAPlainAndroidWindow() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val pkg = inst.targetContext.packageName
        ParcelFileDescriptor.AutoCloseInputStream(inst.uiAutomation.executeShellCommand(
            "am start -W -n $pkg/${MediaPanelTestActivity::class.java.name}")).use { it.readBytes() }
        lateinit var activity: MediaPanelTestActivity
        lateinit var panel: LyricControlPanel
        val cover = Bitmap.createBitmap(128,128,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(35,90,190)) }
        val custom = Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(24,190,90)) }
        fun bounds(view: View) = Rect().also { view.getGlobalVisibleRect(it) }
        fun nodes(view: View): List<View> = listOf(view) + if(view is ViewGroup) (0 until view.childCount).flatMap { nodes(view.getChildAt(it)) } else emptyList()
        fun node(description: String) = nodes(panel).single { it.contentDescription?.toString() == description }
        fun dp(value: Int) = (value * activity.resources.displayMetrics.density).roundToInt()
        fun saveCrop(name: String, area: Rect, image: Bitmap) {
            val crop = Bitmap.createBitmap(image, area.left, area.top, area.width(), area.height())
            java.io.File(inst.targetContext.getExternalFilesDir(null), name).outputStream().use {
                crop.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        inst.runOnMainSync {
            activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<MediaPanelTestActivity>().single()
            panel = LyricControlPanel(activity)
            panel.bindSong(null, 163000, MediaTrackMeta.TrackMeta("Blues", "测试歌手", "Album", 326000))
            panel.setCover(cover)
            panel.setPlaying(true)
            activity.setContentView(FrameLayout(activity).apply {
                setBackgroundColor(Color.WHITE)
                addView(panel, FrameLayout.LayoutParams(-1,-2).apply { setMargins(dp(16), dp(24), dp(16), 0) })
            })
        }
        try {
            inst.waitForIdleSync()
            lateinit var area: Rect
            lateinit var seek: Rect
            inst.runOnMainSync {
                area = bounds(panel)
                val art = bounds(node("打开音乐解读"))
                val title = bounds(node("歌名，打开 Lyrico"))
                val artist = bounds(node("歌手"))
                val play = bounds(node("暂停"))
                seek = bounds(node("播放进度"))
                val times = nodes(panel).filterIsInstance<TextView>().map { it.text.toString() }
                assertTrue(times.containsAll(listOf("02:43", "05:26")))
                assertEquals(dp(44), art.width())
                assertEquals(dp(16), art.left - area.left)
                assertTrue(title.left >= art.right)
                assertTrue(artist.left >= art.right)
                assertTrue("progress belongs below the whole header", seek.top >= art.bottom)
                assertEquals(dp(42), play.width())
                assertEquals(area.centerX(), play.centerX(), 1)
                val previousSpacing = play.centerX() - bounds(node("上一首")).centerX()
                assertEquals(previousSpacing, bounds(node("下一首")).centerX() - play.centerX(), 1)
                if (activity.resources.configuration.fontScale == 1f && area.width() >= dp(348)) {
                    assertEquals(dp(141), area.height(), dp(3))
                    assertEquals(dp(76), seek.centerY() - area.top, dp(3))
                    assertEquals(dp(65), previousSpacing, 1)
                }
                assertTrue((node("打开音乐解读") as ImageView).drawable.let { it as BitmapDrawable }.bitmap.sameAs(cover))
            }
            val glass = inst.uiAutomation.takeScreenshot()
            val blue = glass.getPixel(seek.left + seek.width() / 4, seek.centerY())
            val tip = glass.getPixel(seek.left + (seek.width() * .49f).roundToInt(), seek.centerY())
            assertEquals(MediaPanelPalette.from(cover).fill, blue)
            assertTrue("the fill becomes nearly white near its rounded end", Color.red(tip) > 235)
            assertNotEquals(blue, glass.getPixel(seek.right - seek.width() / 4, seek.centerY()))
            val glowY = seek.centerY() - dp(4)
            val glow = glass.getPixel(seek.centerX() - dp(17), glowY)
            val background = glass.getPixel(seek.left + seek.width() / 4, glowY)
            assertTrue("the glow is visible above the track and tinted blue", Color.blue(glow) - Color.red(glow) >
                    Color.blue(background) - Color.red(background) + 8)
            saveCrop("media-panel-glass.png", area, glass)

            val warmCover = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(185, 118, 64))
            }
            val warm = MediaPanelPalette.from(warmCover)
            assertTrue(Color.red(warm.fill) > Color.blue(warm.fill) + 75)
            assertTrue(Color.red(warm.glow) > Color.blue(warm.glow) + 100)
            assertTrue(Color.red(warm.glassBottom) > Color.blue(warm.glassBottom))
            inst.runOnMainSync { panel.setCover(warmCover) }
            inst.waitForIdleSync(); Thread.sleep(100)
            val warmImage = inst.uiAutomation.takeScreenshot()
            assertEquals(warm.fill, warmImage.getPixel(seek.left + seek.width() / 4, seek.centerY()))
            val warmRim = warmImage.getPixel(area.centerX(), area.top + 1)
            assertTrue("the top edge adopts the cover hue", Color.red(warmRim) > Color.blue(warmRim))
            saveCrop("media-panel-warm.png", area, warmImage)

            val grayscale = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }
            assertEquals(MediaPanelPalette.Default, MediaPanelPalette.from(grayscale))
            inst.runOnMainSync { panel.setCover(cover) }
            for(mode in listOf(0,1,2,3,4)) {
                inst.runOnMainSync { panel.setAppearance(mapOf("background_mode" to mode,"custom_opacity" to 100,"custom_dim" to 0,"flow_enabled" to true), custom); panel.setPlaying(true) }
                inst.waitForIdleSync(); Thread.sleep(220)
            }
            val image = inst.uiAutomation.takeScreenshot()
            val crop = Bitmap.createBitmap(image, area.left,area.top,area.width(),area.height())
            val pixel = crop.getPixel(crop.width/2,12)
            assertTrue("custom image reaches the media card", Color.green(pixel)>Color.red(pixel)*2)
            saveCrop("media-panel-custom.png", area, image)
            inst.runOnMainSync { panel.setAppearance(mapOf("background_mode" to 3)); panel.setPlaying(false) }
            inst.waitForIdleSync(); Thread.sleep(150)
            saveCrop("media-panel-gradient.png", area, inst.uiAutomation.takeScreenshot())
            inst.runOnMainSync { panel.setCover(null) }
            inst.runOnMainSync { assertNull((node("打开音乐解读") as ImageView).drawable) }
        } finally { inst.runOnMainSync { activity.finish() }; inst.waitForIdleSync() }
    }

    private fun assertEquals(expected: Int, actual: Int, tolerance: Int) {
        org.junit.Assert.assertEquals(expected.toDouble(), actual.toDouble(), tolerance.toDouble())
    }
}
