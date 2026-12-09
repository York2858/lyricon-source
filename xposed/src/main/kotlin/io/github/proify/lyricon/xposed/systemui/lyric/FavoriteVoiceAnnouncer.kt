package io.github.proify.lyricon.xposed.systemui.lyric

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.MediaMetadata
import android.media.session.MediaController
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.util.Log
import android.widget.Toast
import io.github.proify.lyricon.app.bridge.FavoriteClient
import io.github.proify.lyricon.app.bridge.FavoriteTrack
import io.github.proify.lyricon.xposed.systemui.util.MediaTrackMeta
import io.github.proify.lyricon.xposed.systemui.util.SystemUIMediaUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 喜爱操作与语音播报桥接器（运行在 SystemUI 进程内）：
 * - 按需绑定报幕（io.github.soclear.songcue）的 AnnounceService，在点击「喜爱 / 取消喜爱」时播报“已收藏”/“已取消收藏”；
 * - 播报完毕且空闲 30 秒后自动解绑，不增加待机功耗；
 * - 未安装或未连接报幕时静默降级，不影响原有收藏功能。
 */
internal object FavoriteVoiceAnnouncer {
    private const val TAG = "FavoriteVoiceAnnouncer"
    private const val SONGCUE_PACKAGE = "io.github.soclear.songcue"
    private const val SONGCUE_SERVICE = "io.github.soclear.songcue.service.AnnounceService"
    private const val MSG_SPEAK = 2
    private const val MSG_IMPORT_FAVORITE_SETTINGS = 6
    private const val IDLE_UNBIND_DELAY_MS = 30_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var remoteMessenger: Messenger? = null
    private var serviceBound = false
    private var bindingInProgress = false
    private var appContext: Context? = null
    private var speechSerial = 100_000
    private var pendingSpeak: Boolean? = null

    private var toggleJob: Job? = null
    private var toggling = false

    private val idleUnbindRunnable = Runnable { unbindQuietly() }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            mainHandler.post {
                bindingInProgress = false
                remoteMessenger = service?.let(::Messenger)
                val migration = Message.obtain(null, MSG_IMPORT_FAVORITE_SETTINGS).apply {
                    data = legacySettings()
                }
                runCatching { remoteMessenger?.send(migration) }
                val queued = pendingSpeak
                pendingSpeak = null
                queued?.let(::sendSpeak)
                scheduleIdleUnbind()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            mainHandler.post {
                bindingInProgress = false
                remoteMessenger = null
            }
        }

        override fun onBindingDied(name: ComponentName?) {
            mainHandler.post {
                bindingInProgress = false
                remoteMessenger = null
                unbindQuietly()
            }
        }

        override fun onNullBinding(name: ComponentName?) {
            mainHandler.post {
                bindingInProgress = false
                remoteMessenger = null
                unbindQuietly()
            }
        }
    }

    internal fun resolveSpeakText(favorite: Boolean, addedText: String, removedText: String): String {
        val chosen = if (favorite) addedText else removedText
        val trimmed = chosen.trim()
        if (trimmed.isNotEmpty()) return trimmed
        return if (favorite) "已收藏" else "已取消收藏"
    }

    internal fun resolveSpeakVolume(volumePercent: Int): Float =
        (volumePercent.coerceIn(0, 100) / 100f)

    fun importLegacySettings(context: Context) {
        val app = context.applicationContext ?: context
        // Import existing preferences even if the user opens SongCue before the next favorite.
        mainHandler.post {
            appContext = app
            bindService(app)
        }
    }

    fun announce(context: Context, favorite: Boolean) {
        val app = context.applicationContext ?: context
        mainHandler.post {
            mainHandler.removeCallbacks(idleUnbindRunnable)
            if (remoteMessenger != null && sendSpeak(favorite)) return@post
            if (serviceBound && !bindingInProgress) unbindQuietly()
            appContext = app
            pendingSpeak = favorite
            bindService(app)
        }
    }

    fun currentTrack(controller: MediaController?, metadata: MediaMetadata? = controller?.metadata): FavoriteTrack? {
        val player = controller?.packageName ?: LyricViewController.activePackage
        val meta = metadata?.let(MediaTrackMeta::extract)
        val song = LyricViewController.currentSong
        return FavoriteTrack(
            player = player,
            mediaId = metadata?.getString(MediaMetadata.METADATA_KEY_MEDIA_ID).orEmpty(),
            title = meta?.title ?: song?.name.orEmpty(),
            artist = meta?.artist ?: song?.artist.orEmpty(),
            album = meta?.album.orEmpty(),
            duration = meta?.durationMs ?: song?.duration ?: 0L,
        ).takeIf { it.player.isNotBlank() && it.title.isNotBlank() }
    }

    fun toggleCurrent(context: Context) {
        val controller = SystemUIMediaUtils.getMusicController(LyricViewController.activePackage)
        if (NeutronFavoriteControl.toggleIfEnabled(context, controller)) return

        val track = currentTrack(controller)
        if (track == null) {
            Toast.makeText(context, "当前没有可收藏的歌曲", Toast.LENGTH_SHORT).show()
            return
        }
        if (toggling) return
        toggling = true
        toggleJob?.cancel()
        toggleJob = scope.launch {
            try {
                val result = FavoriteClient.toggle(context, track)
                check(result.getBoolean("accepted")) { result.getString("error") ?: "喜爱记录保存失败" }
                val favorite = result.getBoolean("favorite")
                announce(context, favorite)
                Toast.makeText(
                    context,
                    if (favorite) "已收藏：${track.title}" else "已取消收藏：${track.title}",
                    Toast.LENGTH_SHORT,
                ).show()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Toast.makeText(context, error.message ?: "喜爱记录保存失败", Toast.LENGTH_LONG).show()
            } finally {
                toggling = false
                toggleJob = null
            }
        }
    }

    private fun bindService(context: Context) {
        if (bindingInProgress || remoteMessenger != null) return
        val intent = Intent().setComponent(ComponentName(SONGCUE_PACKAGE, SONGCUE_SERVICE))
        bindingInProgress = true
        val ok = runCatching {
            context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }.getOrElse {
            Log.w(TAG, "Cannot bind SongCue AnnounceService", it)
            false
        }
        if (ok) {
            serviceBound = true
        } else {
            bindingInProgress = false
            pendingSpeak = null
        }
    }

    private fun legacySettings() = Bundle().apply {
        putBoolean("favorite_enabled", LyricPrefs.favoriteVoiceAnnounce)
        putString("favorite_added_text", LyricPrefs.favoriteVoiceAddedText)
        putString("favorite_removed_text", LyricPrefs.favoriteVoiceRemovedText)
        putInt("favorite_volume_percent", LyricPrefs.favoriteVoiceVolumePercent)
    }

    private fun sendSpeak(favorite: Boolean): Boolean {
        val remote = remoteMessenger ?: return false
        val settings = legacySettings()
        val volume = resolveSpeakVolume(settings.getInt("favorite_volume_percent"))
        // Older SongCue builds ignore the event and still use these text and volume fields.
        val fallbackText = if (settings.getBoolean("favorite_enabled") && volume > 0f) {
            resolveSpeakText(favorite, settings.getString("favorite_added_text").orEmpty(),
                settings.getString("favorite_removed_text").orEmpty())
        } else ""
        val msg = Message.obtain(null, MSG_SPEAK).apply {
            data = settings.apply {
                putInt("serial", ++speechSerial)
                putBoolean("favorite_event", favorite)
                putString("text", fallbackText)
                putFloat("volume", volume)
                putBoolean("use_saved_voice", true)
                putBoolean("duck", true)
            }
        }
        val sent = runCatching { remote.send(msg); true }.getOrElse { false }
        scheduleIdleUnbind()
        return sent
    }

    private fun scheduleIdleUnbind() {
        mainHandler.removeCallbacks(idleUnbindRunnable)
        mainHandler.postDelayed(idleUnbindRunnable, IDLE_UNBIND_DELAY_MS)
    }

    private fun unbindQuietly() {
        mainHandler.removeCallbacks(idleUnbindRunnable)
        pendingSpeak = null
        remoteMessenger = null
        bindingInProgress = false
        if (serviceBound) {
            serviceBound = false
            appContext?.let { runCatching { it.unbindService(connection) } }
        }
    }
}
