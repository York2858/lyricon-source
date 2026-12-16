package io.github.proify.lyricon.xposed.systemui.lyric

import android.content.Context
import android.media.MediaMetadata
import android.media.Rating
import android.media.session.MediaController
import android.os.Bundle
import android.widget.Toast
import io.github.proify.lyricon.app.bridge.AppBridge.LyricGesturePrefs.PreviousSource

internal object NeutronFavoriteControl {
    private const val PACKAGE = "com.neutroncode.mp"
    private const val TOGGLE_HEART = "io.github.neutronlyrichook.action.TOGGLE_LOCKSCREEN_HEART"

    fun handles(controller: MediaController?): Boolean =
        controller?.packageName == PACKAGE && PreviousSource.entries.any(LyricPrefs::replacesPrevious)

    fun read(metadata: MediaMetadata?): Boolean? =
        metadata?.getRating(MediaMetadata.METADATA_KEY_USER_RATING)
            ?.takeIf { it.ratingStyle == Rating.RATING_HEART && it.isRated }
            ?.hasHeart()

    fun toggleIfEnabled(context: Context, controller: MediaController?): Boolean {
        if (controller == null || !handles(controller)) return false
        runCatching {
            val metadata = checkNotNull(controller.metadata) { "当前没有可喜爱的中子播放器曲目" }
            check(read(metadata) != null) { "中子插件的喜爱功能尚未就绪" }
            val title = metadata.getString(MediaMetadata.METADATA_KEY_TITLE).orEmpty()
                .ifBlank { metadata.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE).orEmpty() }
            check(title.isNotBlank()) { "当前没有可喜爱的中子播放器曲目" }

            // Neutron rechecks this track identity before changing its native rating.
            controller.transportControls.sendCustomAction(TOGGLE_HEART, Bundle().apply {
                putString("id", metadata.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty())
                putString("title", title)
                putString("artist", metadata.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty())
                putString("album", metadata.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty())
            })
        }.onFailure {
            Toast.makeText(context, it.message ?: "无法切换中子播放器喜爱状态", Toast.LENGTH_SHORT).show()
        }
        return true
    }
}
