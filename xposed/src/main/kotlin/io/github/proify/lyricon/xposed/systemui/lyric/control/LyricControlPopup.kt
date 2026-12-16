/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.systemui.lyric.control

import io.github.proify.lyricon.app.bridge.AppBridge.LyricGesturePrefs.PreviousSource
import android.annotation.SuppressLint
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import java.lang.ref.WeakReference
import io.github.proify.android.extensions.dp
import io.github.proify.lyricon.lyric.model.Song
import io.github.proify.lyricon.subscriber.ActivePlayerListener
import io.github.proify.lyricon.subscriber.ProviderInfo
import io.github.proify.lyricon.xposed.logger.YLog
import io.github.proify.lyricon.xposed.systemui.ai.explain.AiExplainLauncher
import io.github.proify.lyricon.xposed.BuildConfig
import io.github.proify.lyricon.app.bridge.ImmersiveLyricsContract
import io.github.proify.lyricon.xposed.systemui.lyric.FavoriteVoiceAnnouncer
import io.github.proify.lyricon.xposed.systemui.lyric.LyricDataHub
import io.github.proify.lyricon.xposed.systemui.lyric.LyricPrefs
import io.github.proify.lyricon.xposed.systemui.lyric.LyricViewController
import io.github.proify.lyricon.xposed.systemui.lyric.NeutronFavoriteControl
import io.github.proify.lyricon.xposed.systemui.lyric.PlaybackControl
import io.github.proify.lyricon.xposed.systemui.util.MediaTrackMeta
import io.github.proify.lyricon.xposed.systemui.util.NotificationCoverHelper
import io.github.proify.lyricon.xposed.systemui.util.SystemUIMediaUtils
import java.io.File
import io.github.proify.lyricon.app.bridge.FavoriteClient
import io.github.proify.lyricon.app.bridge.FavoriteTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import io.github.proify.lyricon.xposed.systemui.lyric.ImmersiveArtwork
import io.github.proify.lyricon.xposed.ModuleEntry
import io.github.proify.lyricon.app.bridge.ImmersiveAppearanceContract

/**
 * 状态栏歌词控制窗口 (Status Bar Lyric Control Popup)
 *
 * 当用户点击状态栏歌词时弹出，提供接近系统播放器控制面板的体验：
 * - 专辑封面、歌名、歌手
 * - 可拖动的播放进度条 + 当前/总时长
 * - 上一首 / 播放暂停 / 下一首
 * - AI 解释歌词：把当前歌词发送给 OpenAI 兼容服务并展示解读
 *
 * 设计取向：类似 iOS 控制中心 / 系统媒体控件的质感——
 * 圆角卡片、层次阴影、半透明磨砂背景、温柔的进出场动画。
 *
 * 由于运行在 SystemUI 系统进程内，视图全部以代码方式构建，不依赖 App 资源。
 *
 * @author Tomakino
 * @since 2026
 */
@SuppressLint("StaticFieldLeak")
@Suppress("unused")
object LyricControlPopup : ActivePlayerListener, NotificationCoverHelper.OnCoverUpdateListener {

    private const val TAG = "LyricControlPopup"
    private const val UPDATE_INTERVAL_MS = 200L

    private const val SCREEN_MARGIN_DP = 16
    private const val SCREEN_VERTICAL_GAP_DP = 4

    /** 卡片顶边与状态栏底边的间距（对齐系统流体云：状态栏 40dp + 8dp）。 */
    private const val STATUS_BAR_GAP_DP = 8
    private const val MIN_WIDTH_DP = 280
    private const val ELEVATION_DP = 28

    /** 拖动：自由移动区间（相对锚点），超出后施加阻尼。 */
    private const val DRAG_FREE_UP_DP = 120
    private const val DRAG_FREE_DOWN_DP = 220

    /** 超出自由区间后的阻尼系数（0~1，越小越"拽不动"，iOS 橡皮筋手感）。 */
    private const val DRAG_DAMPEN = 0.35f

    /** 松手回弹时长（ms）与过冲量（0~1）。 */
    private const val DRAG_SPRING_MS = 320L
    private const val DRAG_BOUNCE = 0.45f

    private val mainHandler = Handler(Looper.getMainLooper())

    // ---- 当前弹窗状态（主线程访问） ----
    private var popup: PopupWindow? = null
    private var panel: LyricControlPanel? = null
    private var anchorView: View? = null

    /** 退场动画进行中：防止退出动画期间再次点击歌词创建新的弹窗（重复显示）。 */
    private var dismissing = false
    private var pendingAnchor: WeakReference<View>? = null
    private val favoriteScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var favoriteJob: Job? = null
    private var favoriteTrack: FavoriteTrack? = null
    private var favorite = false
    private var favoriteWriting = false
    private var favoriteCheckedAt = 0L
    private var surfaceJob: Job? = null
    private var surfaceIdentity = ""
    private var surfaceCoverKey = ""
    private var surfaceCheckedAt = 0L
    private var customBackground: android.graphics.Bitmap? = null
    private var customVersion = ""

    /**
     * 面板交互回调：转发到系统媒体控制器并打开沉浸歌词。
     */
    private val actionListener = object : LyricControlPanel.ActionListener {
        override fun onPrevious() {
            if (LyricPrefs.replacesPrevious(PreviousSource.LYRIC_PANEL)) {
                val target = panel ?: anchorView ?: return
                onFavorite(target)
            } else {
                PlaybackControl.previous()
            }
        }

        override fun onTogglePlay() {
            PlaybackControl.togglePlay()
        }

        override fun onNext() {
            PlaybackControl.next()
        }

        override fun onSeekTo(position: Long) {
            transportControls()?.seekTo(position)
        }

        override fun onImmersiveLyrics(button: View) {
            openImmersiveLyrics(button)
        }

        override fun onCover(button: View) {
            AiExplainLauncher.launch(button, LyricDataHub.immersiveSong()) { dismiss() }
        }

        override fun onTitle(button: View) {
            MusicTagLauncher.launch(button) { dismiss() }
        }

        private fun openImmersiveLyrics(button: View) {
            val context = button.context
            val intent = Intent().setClassName(BuildConfig.APP_PACKAGE_NAME, ImmersiveLyricsContract.ACTIVITY_CLASS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            runCatching { context.startActivity(intent) }
                .onSuccess { dismiss() }
                .onFailure {
                    YLog.error("LyricControlPopup", "Failed to open immersive lyrics", it)
                    android.widget.Toast.makeText(context, "无法打开沉浸歌词，请确认词幕已安装", android.widget.Toast.LENGTH_SHORT).show()
                }
        }

        override fun onFavorite(button: View) {
            if (favoriteWriting) return
            val controller = SystemUIMediaUtils.getMusicController(LyricViewController.activePackage)
            if (NeutronFavoriteControl.toggleIfEnabled(button.context, controller)) return

            val track = FavoriteVoiceAnnouncer.currentTrack(controller) ?: return
            val target = panel ?: return
            favoriteJob?.cancel()
            favoriteWriting = true
            target.setFavorite(favorite, busy = true)
            favoriteJob = favoriteScope.launch {
                try {
                    val result = FavoriteClient.toggle(button.context, track)
                    check(result.getBoolean("accepted")) { result.getString("error") ?: "喜爱记录保存失败" }
                    if (currentFavoriteTrack() == track && panel === target) {
                        favoriteTrack = track
                        favorite = result.getBoolean("favorite")
                        target.setFavorite(favorite)
                    }
                    FavoriteVoiceAnnouncer.announce(button.context, result.getBoolean("favorite"))
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    android.widget.Toast.makeText(button.context, error.message ?: "喜爱记录保存失败", android.widget.Toast.LENGTH_LONG).show()
                } finally {
                    favoriteWriting = false
                    favoriteJob = null
                    refreshFavorite(force = true)
                }
            }
        }
    }

    /**
     * 系统媒体元数据回调：元数据更新（切歌、标题/歌手/时长变化）时立即刷新面板。
     */
    private val mediaCallback = object : SystemUIMediaUtils.MediaControllerCallback {
        override fun onMediaChanged(controller: MediaController, metadata: MediaMetadata) {
            if (controller.packageName != LyricViewController.activePackage) return
            runOnMainThread { refreshPanel() }
        }
    }

    /**
     * 高频进度刷新任务：[LyricViewController] 持续写入逻辑进度，
     * 这里以固定间隔采样并刷新面板；拖动进度条时由面板自行抑制。
     */
    private val positionUpdater = object : Runnable {
        override fun run() {
            val showingPopup = popup ?: return
            if (!showingPopup.isShowing) return
            panel?.updatePosition(LyricViewController.currentLogicPosition)
            refreshFavorite()
            if (android.os.SystemClock.elapsedRealtime() - surfaceCheckedAt >= 1000) refreshCover()
            mainHandler.postDelayed(this, UPDATE_INTERVAL_MS)
        }
    }

    // -------------------------------------------------------------------------
    // ActivePlayerListener：面板显示期间跟随歌曲/播放状态实时刷新
    // -------------------------------------------------------------------------

    override fun onActiveProviderChanged(providerInfo: ProviderInfo?) {
        if (popup?.isShowing != true) return
        runOnMainThread { refreshPanel() }
    }

    override fun onSongChanged(song: Song?) {
        if (popup?.isShowing != true) return
        runOnMainThread {
            refreshPanel()
            refreshCover()
        }
    }

    override fun onReceiveText(text: String?) = Unit

    override fun onPlaybackStateChanged(isPlaying: Boolean) {
        if (popup?.isShowing != true) return
        runOnMainThread { panel?.setPlaying(isPlaying) }
    }

    override fun onPositionChanged(position: Long) = Unit

    override fun onSeekTo(position: Long) = Unit

    override fun onDisplayTranslationChanged(isDisplayTranslation: Boolean) = Unit

    override fun onDisplayRomaChanged(isDisplayRoma: Boolean) = Unit

    // -------------------------------------------------------------------------
    // NotificationCoverHelper.OnCoverUpdateListener：封面写盘完成后刷新面板
    // -------------------------------------------------------------------------

    /**
     * 封面文件写入完成后回调（主线程）。此时 cover.png 已是新歌封面，
     * 直接刷新可避免与写盘时序错位导致"切歌后封面不刷新"。
     */
    override fun onCoverUpdated(packageName: String, coverFile: File) {
        if (packageName != LyricViewController.activePackage) return
        runOnMainThread { refreshCover() }
    }

    // -------------------------------------------------------------------------
    // 公开 API
    // -------------------------------------------------------------------------

    /**
     * 在 [anchorView] 附近显示控制窗口（若已在显示则切换为关闭）。
     * 通常由点击状态栏歌词视图触发。
     */
    @SuppressLint("ClickableViewAccessibility")
    @JvmStatic
    fun show(anchorView: View) {
        // 正在显示或退场动画中：视为"已显示"，再次点击 = 关闭（toggle），
        // 避免退场 200ms 内重复创建弹窗
        if (dismissing) {
            pendingAnchor = WeakReference(anchorView)
            return
        }
        if (popup?.isShowing == true) {
            dismiss()
            return
        }
        this.anchorView = anchorView
        val context = anchorView.context

        // iPad 式卡片宽度：贴近屏幕宽度，留少量边距
        val dm = context.resources.displayMetrics
        val screenWidth = dm.widthPixels
        val margin = SCREEN_MARGIN_DP.dp
        val popupWidth = (screenWidth - margin * 2).coerceAtLeast(MIN_WIDTH_DP.dp)

        val panel = LyricControlPanel(context).apply {
            actionListener = this@LyricControlPopup.actionListener
            setPlaying(LyricViewController.isPlaying)
        }
        this.panel = panel
        refreshPanel()
        refreshCover()

        val window = PopupWindow(
            panel,
            popupWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            // 非焦点、非模态：卡片外的触摸/滑动直达 SystemUI 下层，
            // 不拦截通知栏下拉、边缘手势等系统操作；
            // 同时保留 outsideTouchable：外部触摸的观察事件（坐标在窗口外的 DOWN）
            // 照常送达以触发点击关闭，两者互不冲突
            isFocusable = false
            isTouchModal = false
            isOutsideTouchable = true
            setIsLaidOutInScreen(true)
            elevation = ELEVATION_DP.dp.toFloat()
            setBackgroundDrawable(null /* 透明，由卡片负责圆角与阴影 */)
            // 禁用裁剪：允许卡片 overscroll 时 translationY 超出窗口边界
            isClippingEnabled = false
            // 外部触摸：先播放收走动画再关窗；返回 true 拦截默认的瞬间擦除
            setTouchInterceptor { view, event ->
                val outside =
                    event.action == MotionEvent.ACTION_DOWN &&
                            (event.x < 0f || event.x >= view.width ||
                                    event.y < 0f || event.y >= view.height)
                if (outside || event.action == MotionEvent.ACTION_OUTSIDE) {
                    // 注意：此处处于 PopupWindow.apply {} 内，裸调用 dismiss()
                    // 会解析为 PopupWindow.dismiss()（瞬间擦除）；
                    // 必须显式指向本对象的动画关闭实现
                    this@LyricControlPopup.dismiss()
                    true
                } else {
                    false
                }
            }
            setOnDismissListener { cleanup() }
        }
        popup = window

        // Use screen coordinates: floating controls can be anywhere on the screen.
        val x = (screenWidth - popupWidth) / 2
        val anchorLocation = IntArray(2)
        anchorView.getLocationOnScreen(anchorLocation)
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(popupWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST)
        )
        val below = anchorLocation[1] + anchorView.height + SCREEN_VERTICAL_GAP_DP.dp
        val maxY = (dm.heightPixels - panel.measuredHeight - margin).coerceAtLeast(0)
        val statusBarBottom = statusBarHeightPx(context) + STATUS_BAR_GAP_DP.dp
        val y = (if (below <= maxY) maxOf(below, statusBarBottom)
            else anchorLocation[1] - panel.measuredHeight - SCREEN_VERTICAL_GAP_DP.dp)
            .coerceIn(0, maxY)
        try {
            window.showAtLocation(anchorView, Gravity.TOP or Gravity.START, x, y)
            // 遍历 PopupWindow 的所有祖先视图，逐层禁用裁剪，
            // 确保卡片 overscroll translationY 不会被任何中间层截断
            var ancestor: ViewGroup? = window.contentView.parent as? ViewGroup
            while (ancestor != null) {
                ancestor.clipChildren = false
                ancestor.clipToPadding = false
                ancestor = ancestor.parent as? ViewGroup
            }
            ControlAnimations.playEnter(panel)
            // 监听歌曲/进度/系统媒体元数据/封面写盘完成，刷新面板
            LyricDataHub.addListener(this)
            SystemUIMediaUtils.registerListener(mediaCallback)
            NotificationCoverHelper.registerListener(this)
            mainHandler.removeCallbacks(positionUpdater)
            mainHandler.post(positionUpdater)
        } catch (e: Exception) {
            YLog.error(TAG, "Failed to show control popup", e)
        }
    }

    /** 关闭控制窗口并注销监听（AI 解读界面由 App 进程管理，无需在此处理）。 */
    @JvmStatic
    fun dismiss() {
        if (dismissing) return
        dismissing = true

        LyricDataHub.removeListener(this)
        SystemUIMediaUtils.unregisterListener(mediaCallback)
        NotificationCoverHelper.unregisterListener(this)

        val window = popup ?: run {
            dismissing = false
            return
        }
        val root = panel
        popup = null
        panel = null
        mainHandler.removeCallbacks(positionUpdater)
        if (window.isShowing) {
            if (root != null) {
                ControlAnimations.playExit(root) { window.dismiss() }
            } else {
                window.dismiss()
            }
        } else {
            dismissing = false
        }
    }

    /** 当前是否有控制窗口正在显示。 */
    @JvmStatic
    val isShowing: Boolean get() = popup?.isShowing == true

    /**
     * 仅当控制窗口仍以 [owner] 为锚点时关闭。用于视图销毁时安全回收，避免误关其它控制窗口。
     */
    @JvmStatic
    fun dismissIfOwnedBy(owner: View) {
        if (pendingAnchor?.get() === owner) pendingAnchor = null
        if (anchorView === owner) dismiss()
    }

    // -------------------------------------------------------------------------
    // 封面 / 媒体控制 / 线程工具
    // -------------------------------------------------------------------------

    /**
     * 刷新面板：曲目元数据优先取自系统媒体会话（[MediaTrackMeta]），
     * 缺失字段回退到 [LyricViewController.currentSong]，歌词仍以 Song 为准。
     */
    private fun refreshPanel() {
        val panel = panel ?: return
        panel.bindSong(
            song = LyricViewController.currentSong,
            position = LyricViewController.currentLogicPosition,
            systemMeta = MediaTrackMeta.resolve(LyricViewController.activePackage)
        )
        refreshFavorite(force = true)
        refreshCover()
    }

    private fun currentFavoriteTrack(): FavoriteTrack? = FavoriteVoiceAnnouncer.currentTrack(
        SystemUIMediaUtils.getMusicController(LyricViewController.activePackage)
    )

    private fun refreshFavorite(force: Boolean = false) {
        val target = panel ?: return
        if (favoriteWriting) return
        val controller = SystemUIMediaUtils.getMusicController(LyricViewController.activePackage)
        val metadata = controller?.metadata
        if (NeutronFavoriteControl.handles(controller)) {
            favoriteJob?.cancel()
            favoriteJob = null
            favoriteTrack = null
            val rating = NeutronFavoriteControl.read(metadata)
            target.setFavorite(rating == true, available = rating != null)
            return
        }

        val track = FavoriteVoiceAnnouncer.currentTrack(controller, metadata)
        if (track == null) { target.setFavorite(false, available = false); return }
        val changed = track != favoriteTrack
        if (!changed && !force && android.os.SystemClock.elapsedRealtime() - favoriteCheckedAt < 5000) return
        if (favoriteJob?.isActive == true && !changed) return
        favoriteJob?.cancel()
        favoriteTrack = track
        if (changed) favorite = false
        target.setFavorite(favorite)
        favoriteCheckedAt = android.os.SystemClock.elapsedRealtime()
        favoriteJob = favoriteScope.launch {
            val result = runCatching { FavoriteClient.request(target.context, track) }.getOrNull()
            if (favoriteTrack == track && currentFavoriteTrack() == track && panel === target &&
                result?.getBoolean("accepted") == true
            ) {
                favorite = result.getBoolean("favorite")
                target.setFavorite(favorite)
            }
        }
    }

    private data class PanelArtwork(
        val coverKey: String,
        val bitmap: android.graphics.Bitmap?,
        val palette: MediaPanelPalette,
        val preferences: Map<String, *>,
        val customVersion: String,
        val customBackground: android.graphics.Bitmap?
    )

    /** 从当前活跃播放器的封面缓存加载图片，并刷新面板封面与背景取色。 */
    private fun refreshCover() {
        val target = panel ?: return
        val track = currentFavoriteTrack()
        val identity = track?.let { "${it.player}/${it.title}/${it.artist}" }.orEmpty()
        if (identity != surfaceIdentity) {
            surfaceJob?.cancel(); surfaceIdentity = identity; surfaceCoverKey = ""; target.setCover(null)
        }
        if (surfaceJob?.isActive == true) return
        surfaceCheckedAt = android.os.SystemClock.elapsedRealtime()
        val knownKey = surfaceCoverKey
        surfaceJob = favoriteScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val cover = track?.let { ImmersiveArtwork.load(it.player, it.title, it.artist, knownKey) } ?: ImmersiveArtwork.Cover("")
                    val bitmap = cover.bytes?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
                    val preferences = runCatching { ModuleEntry.instance.getRemotePreferences(ImmersiveAppearanceContract.PREFERENCES).all.toMap() }
                        .getOrDefault(emptyMap<String, Any>())
                    val version = preferences[ImmersiveAppearanceContract.CUSTOM_VERSION] as? String ?: ""
                    val custom = if (version == customVersion) customBackground else if (version.isBlank()) null else runCatching {
                        android.os.ParcelFileDescriptor.AutoCloseInputStream(ModuleEntry.instance.openRemoteFile(ImmersiveAppearanceContract.CUSTOM_FILE)).use {
                            android.graphics.BitmapFactory.decodeStream(it)
                        }
                    }.getOrNull()
                    PanelArtwork(cover.key, bitmap, MediaPanelPalette.from(bitmap), preferences, version, custom)
                }
                if (panel !== target || surfaceIdentity != identity) return@launch
                if (result.coverKey != knownKey || result.bitmap != null) {
                    target.setCover(result.bitmap, result.palette)
                    surfaceCoverKey = result.coverKey
                }
                customVersion = result.customVersion
                customBackground = result.customBackground
                target.setAppearance(result.preferences, customBackground)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                YLog.error(TAG, "Failed to refresh media artwork", error)
            }
        }
    }

    private fun transportControls(): MediaController.TransportControls? {
        return try {
            SystemUIMediaUtils.getController(LyricViewController.activePackage)
                ?.transportControls
        } catch (e: Exception) {
            YLog.error(TAG, "Failed to obtain transport controls", e)
            null
        }
    }

    /** 若主线程则直接执行，否则邮寄到主线程。 */
    private fun runOnMainThread(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainHandler.post { action() }
        }
    }

    /** 状态栏高度（px），取系统 dimen，取不到时按 24dp 估算。 */
    private fun statusBarHeightPx(context: android.content.Context): Int {
        val res = context.resources
        val id = res.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) res.getDimensionPixelSize(id) else (24 * res.displayMetrics.density).toInt()
    }

    /** 弹窗被系统/外部关闭后的资源回收。 */
    private fun cleanup() {
        surfaceJob?.cancel(); surfaceJob = null; surfaceIdentity = ""; surfaceCoverKey = ""; surfaceCheckedAt = 0
        customBackground = null; customVersion = ""
        val queuedAnchor = pendingAnchor?.get()
        pendingAnchor = null
        LyricDataHub.removeListener(this)
        mainHandler.removeCallbacks(positionUpdater)
        SystemUIMediaUtils.unregisterListener(mediaCallback)
        NotificationCoverHelper.unregisterListener(this)
        dismissing = false
        popup = null
        panel = null
        anchorView = null
        if (queuedAnchor?.isAttachedToWindow == true) {
            mainHandler.post { if (queuedAnchor.isAttachedToWindow) show(queuedAnchor) }
        }
    }
}
