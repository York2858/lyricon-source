package io.github.proify.lyricon.xposed.systemui.lyric

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.MediaMetadata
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
    private const val IDLE_UNBIND_DELAY_MS = 30_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var remoteMessenger: Messenger? = null
    private var serviceBound = false
    private var bindingInProgress = false
    private var appContext: Context? = null
    private var speechSerial = 100_000
    private var pendingSpeak: PendingSpeak? = null

    private data class PendingSpeak(val text: String, val volume: Float)

    private var toggleJob: Job? = null
    private var toggling = false

    private val idleUnbindRunnable = Runnable { unbindQuietly() }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            mainHandler.post {
                bindingInProgress = false
                remoteMessenger = service?.let(::Messenger)
                val queued = pendingSpeak
                pendingSpeak = null
                if (queued != null && queued.text.isNotBlank()) {
                    sendSpeak(queued.text, queued.volume)
                }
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

    fun announce(context: Context, favorite: Boolean) {
        if (!LyricPrefs.favoriteVoiceAnnounce) return
        val volume = resolveSpeakVolume(LyricPrefs.favoriteVoiceVolumePercent)
        if (volume <= 0f) return
        val text = resolveSpeakText(
            favorite = favorite,
            addedText = LyricPrefs.favoriteVoiceAddedText,
            removedText = LyricPrefs.favoriteVoiceRemovedText,
        )
        val app = context.applicationContext ?: context
        appContext = app
        mainHandler.post {
            mainHandler.removeCallbacks(idleUnbindRunnable)
            val remote = remoteMessenger
            if (remote != null) {
                if (!sendSpeak(text, volume)) {
                    remoteMessenger = null
                    pendingSpeak = PendingSpeak(text, volume)
                    bindService(app)
                }
            } else {
                pendingSpeak = PendingSpeak(text, volume)
                bindService(app)
            }
        }
    }

    fun currentTrack(): FavoriteTrack? {
        val controller = SystemUIMediaUtils.getMusicController(LyricViewController.activePackage)
        val player = controller?.packageName ?: LyricViewController.activePackage
        val metadata = controller?.metadata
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
        val track = currentTrack()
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

    private fun sendSpeak(text: String, volume: Float): Boolean {
        val remote = remoteMessenger ?: return false
        val msg = Message.obtain(null, MSG_SPEAK).apply {
            data = Bundle().apply {
                putInt("serial", ++speechSerial)
                putString("text", text)
                putFloat("volume", volume.coerceIn(0f, 1f))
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
