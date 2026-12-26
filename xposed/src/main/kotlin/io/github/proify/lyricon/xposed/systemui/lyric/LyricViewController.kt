/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.systemui.lyric

import android.media.MediaMetadata
import android.util.Log
import io.github.proify.lyricon.common.util.CoverImages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.proify.lyricon.lyric.model.Song
import io.github.proify.lyricon.lyric.model.isSameTrackAs
import io.github.proify.lyricon.lyric.style.LyricStyle
import io.github.proify.lyricon.lyric.style.TextStyle
import io.github.proify.lyricon.statusbarlyric.StatusBarLyric
import io.github.proify.lyricon.statusbarlyric.logo.CoverStrategy
import io.github.proify.lyricon.subscriber.ActivePlayerListener
import io.github.proify.lyricon.subscriber.ProviderInfo
import io.github.proify.lyricon.xposed.logger.YLog
import io.github.proify.lyricon.xposed.systemui.util.NotificationCoverHelper
import io.github.proify.lyricon.xposed.systemui.util.SystemUIMediaUtils
import java.io.File

/**
 * 歌词视图核心控制器 (Lyric View Controller)
 * * 负责接收播放器状态、歌曲信息及系统 UI 变更，并将数据分发至所有已注册的状态栏控制器。
 * * @author Tomakino
 * @since 2026
 */
object LyricViewController : ActivePlayerListener,
    NotificationCoverHelper.OnCoverUpdateListener {

    private const val TAG = "LyricViewController"
    private const val DEBUG = true

    /** 当前播放状态 */
    @Volatile
    var isPlaying: Boolean = false
        private set

    /** 当前活跃播放器的包名 */
    @Volatile
    var activePackage: String = ""
        private set

    /** 是否显示翻译内容 */
    @Volatile
    private var isDisplayTranslation: Boolean = true

    /** 是否显示罗马音内容 */
    @Volatile
    private var isDisplayRoma: Boolean = true

    /** 当前歌曲的逻辑播放进度（毫秒） */
    @Volatile
    var currentLogicPosition: Long = 0
        private set

    /** 当前播放歌曲（已加工），供控制窗口读取歌名/歌手/歌词 */
    @Volatile
    var currentSong: Song? = null
        private set

    /** 当前活跃提供者信息，供晚创建或重建的状态栏控制器同步 Logo 与包名 */
    @Volatile
    private var currentProviderInfo: ProviderInfo? = null

    /** 最近收到的纯文本歌词 */
    @Volatile
    private var currentText: String? = null

    /** 当前歌词内容类型 */
    @Volatile
    private var currentContentMode: ContentMode = ContentMode.NONE

    /** 最近生效的封面文件 */
    @Volatile
    private var currentCoverFile: File? = null

    private enum class ContentMode {
        NONE, SONG, TEXT
    }

    init {
        if (DEBUG) YLog.debug(TAG, "Initializing LyricViewController...")
        // 注册数据总线、系统钩子及封面更新监听
        LyricDataHub.addListener(this)
        NotificationCoverHelper.registerListener(this)
    }

    /**
     * 提前完成单例初始化。
     *
     * 本对象在被首次引用时才注册到 [LyricDataHub]；若初始化晚于播放器数据到达，
     * 之前的回调会全部丢失（状态栏歌词与悬浮窗歌词都拿不到数据）。
     * 因此由 [io.github.proify.lyricon.xposed.systemui.SystemUIHooker] 在启动阶段主动调用。
     */
    fun initialize() = Unit

    private var rewindSince: Long? = null

    /**
     * 当歌曲发生切换时回调。
     * @param song 新歌曲对象，若停止播放则为 null
     */
    override fun onSongChanged(song: Song?) {
        rewindSince = null
        YLog.info(TAG, "onSongChanged: ${song?.name}, translatedLines=${song?.lyrics?.count { !it.translation.isNullOrBlank() } ?: 0}")
        val sameTrack = currentSong.isSameTrackAs(song)
        if (!sameTrack) {
            currentLogicPosition = runCatching {
                val controller = SystemUIMediaUtils.getController(activePackage)
                val title = controller?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
                if (song?.name != null && title.equals(song.name, ignoreCase = true)) {
                    controller?.playbackState?.position?.coerceAtLeast(0) ?: 0L
                } else 0L
            }.getOrDefault(0L)
        }
        Log.i("LyriconTrack", "Apply ${song?.name}, sameTrack=$sameTrack, position=$currentLogicPosition")
        this.currentSong = song
        this.currentContentMode = if (song != null) ContentMode.SONG else ContentMode.NONE
        if (song != null) this.currentText = null

        updateAllControllers {
            lyricView.setSong(song)
            refreshTranslationVisibility(lyricView)
            lyricView.seekTo(currentLogicPosition)
        }

        updateFloatingLyric {
            it.setSong(song)
            refreshTranslationVisibility(it, floating = true)
            it.seekTo(currentLogicPosition)
        }

        refreshPositionDemand()
        updateCoverFileFromSong(song)
    }

    private fun updateCoverFileFromSong(song: Song?) {
        val activePackage = this.activePackage
        val name = song?.name
        val artist = song?.artist
        if (activePackage.isBlank() || name.isNullOrBlank() || artist.isNullOrBlank()) {
            return
        }
        val file = NotificationCoverHelper.getCachedCoverFile(activePackage, name, artist)
        if (file != null && file.exists()) {
            YLog.info(TAG, "Cover cache file found: $name - $artist")
            updateCoverFile(file)
        }
    }

    /**
     * 当活跃播放源发生切换时回调（如从网易云切换至 QQ 音乐）。
     * @param providerInfo 播放器信息
     */
    override fun onActiveProviderChanged(providerInfo: ProviderInfo?) {
        YLog.info(TAG, "onActiveProviderChanged: $providerInfo")

        isPlaying = false
        this.currentProviderInfo = providerInfo
        this.currentSong = null
        this.currentText = null
        this.currentContentMode = ContentMode.NONE
        this.currentCoverFile = null
        this.lastCoverSignature = null
        this.activePackage = providerInfo?.playerPackageName.orEmpty()
        LyricPrefs.activePackageName = this.activePackage

        updateAllControllers {
            resetViewForNewPlayer(this, providerInfo)
        }

        refreshPositionDemand()

        updateFloatingLyric {
            it.setSong(null)
            it.setPlaying(false)
            it.updateStyle(LyricPrefs.floatingLyricStyle)
            it.logoView.apply {
                this.activePackage = providerInfo?.playerPackageName.orEmpty()
                this.providerLogo = providerInfo?.logo
            }
        }
    }

    /**
     * 播放状态变更回调（播放/暂停）。
     * @param isPlaying 播放状态
     */
    override fun onPlaybackStateChanged(isPlaying: Boolean) {
        if (this.isPlaying == isPlaying) return
        YLog.info(TAG, "onPlaybackStateChanged: $isPlaying")

        rewindSince = null
        this.isPlaying = isPlaying
        updateAllControllers { lyricView.setPlaying(isPlaying) }
        updateFloatingLyric { it.setPlaying(isPlaying) }
        refreshPositionDemand()
    }

    /**
     * LyricDataHub 已在主线程分发进度。
     * @param position 当前逻辑时间戳
     */
    override fun onPositionChanged(position: Long) {
        // A transient unavailable position must not restart both displays.
        if (isPlaying && position < currentLogicPosition - 120L) {
            if (position <= 0L) {
                rewindSince = null
                return
            }
            val now = android.os.SystemClock.elapsedRealtime()
            val since = rewindSince ?: now.also { rewindSince = it }
            if (now - since < 150L) return
            onSeekTo(position)
            return
        }
        rewindSince = null
        if (!isPlaying || position < currentLogicPosition) {
            if (!isPlaying) onSeekTo(position)
            return
        }
        this.currentLogicPosition = position
        StatusBarViewManager.forEach { it.lyricView.setPosition(position) }
        updateFloatingLyric { it.setPosition(position) }
    }

    /**
     * 用户手动调整进度（Seek）时的回调。
     * @param position 目标时间戳
     */
    override fun onSeekTo(position: Long) {
        rewindSince = null
        this.currentLogicPosition = position
        updateAllControllers { lyricView.seekTo(position) }
        updateFloatingLyric { it.seekTo(position) }
    }

    /**
     * 接收到纯文本歌词时的回调（通常用于未匹配到 Lrc 的情况）。
     * @param text 歌词文本内容
     */
    override fun onReceiveText(text: String?) {
        YLog.info(TAG, "onReceiveText: $text")
        this.currentText = text
        this.currentContentMode = if (!text.isNullOrBlank()) ContentMode.TEXT else ContentMode.NONE
        updateAllControllers { lyricView.setText(text) }
        updateFloatingLyric { it.setText(text) }
    }

    /**
     * 翻译显示开关状态变更。
     * @param isDisplayTranslation 是否开启
     */
    override fun onDisplayTranslationChanged(isDisplayTranslation: Boolean) {
        YLog.info(TAG, "onDisplayTranslationChanged: $isDisplayTranslation")

        this.isDisplayTranslation = isDisplayTranslation
        updateAllControllers { refreshTranslationVisibility(lyricView) }
        updateFloatingLyric { refreshTranslationVisibility(it, floating = true) }
    }

    /**
     * 罗马音显示开关状态变更。
     * @param isDisplayRoma 是否开启
     */
    override fun onDisplayRomaChanged(isDisplayRoma: Boolean) {
        YLog.info(TAG, "onDisplayRomaChanged: $isDisplayRoma")

        this.isDisplayRoma = isDisplayRoma
        updateAllControllers { lyricView.updateDisplayTranslation(displayRoma = isDisplayRoma) }
        updateFloatingLyric { it.updateDisplayTranslation(displayRoma = isDisplayRoma) }
    }

    /**
     * 应用全局配置更新（如字体颜色、阴影等样式变更）。
     * @param style 新的歌词样式配置
     */
    fun applyConfigurationUpdate(style: LyricStyle, reprocessData: Boolean = true) {
        updateAllControllers { updateLyricStyle(style) }
        StatusBarViewManager.runOnMainThread {
            FloatingLyricController.updateLyricStyle(LyricPrefs.floatingLyricStyle)
        }
        if (reprocessData) {
            LyricDataHub.reprocessCurrentSong()
        } else {
            // 纯展示配置（颜色、字号、边距等）复用已加工数据，只重做显示层变换。
            LyricDataHub.refreshDisplayForMode()
        }
    }

    fun restoreCurrentPosition() {
        updateAllControllers { lyricView.seekTo(currentLogicPosition) }
        updateFloatingLyric { it.seekTo(currentLogicPosition) }
    }

    /**
     * 将当前活跃的播放器、歌词内容、播放状态、封面与进度同步到单个状态栏控制器。
     *
     * 用于新创建的状态栏控制器（如重启晚注入、锁屏解锁/横竖屏/主题切换导致状态栏重建）
     * 补齐此前已经到达的播放状态，避免视图停留在初始空状态（isPlaying=false, song=null）。
     */
    fun syncController(controller: StatusBarViewController) {
        StatusBarViewManager.runOnMainThread {
            runCatching {
                val view = controller.lyricView
                val provider = currentProviderInfo
                val pkg = activePackage
                val cover = currentCoverFile

                view.logoView.apply {
                    this.activePackage = pkg
                    this.providerLogo = provider?.logo
                    this.coverFile = cover
                    (strategy as? CoverStrategy)?.updateContent()
                }
                if (cover != null) {
                    controller.updateCoverThemeColors(cover)
                }

                when (currentContentMode) {
                    ContentMode.SONG -> {
                        view.setSong(currentSong)
                        refreshTranslationVisibility(view)
                        view.updateDisplayTranslation(displayRoma = isDisplayRoma)
                        view.seekTo(currentLogicPosition)
                    }

                    ContentMode.TEXT -> {
                        view.setText(currentText)
                        refreshTranslationVisibility(view)
                        view.updateDisplayTranslation(displayRoma = isDisplayRoma)
                    }

                    ContentMode.NONE -> {
                        view.setSong(null)
                    }
                }

                view.setPlaying(isPlaying)
                view.updateVisibility()
                refreshPositionDemand()
            }.onFailure { e ->
                YLog.error(TAG, "syncController error", e)
            }
        }
    }

    /**
     * 根据当前可见歌词重新评估进度需求。
     *
     * 所有歌词视图都不可见时通知订阅端降频，只保留最新位置，
     * 避免歌词隐藏后仍持续进行高频轮询与主线程分发。
     */
    fun refreshPositionDemand() {
        StatusBarViewManager.runOnMainThread {
            val required = StatusBarViewManager.controllers.any { it.lyricView.isPositionTracking } ||
                    FloatingLyricController.lyricViewOrNull()?.isPositionTracking == true
            LyricDataHub.updatePositionDemand(required)
        }
    }

    /**
     * 针对新播放器重置视图状态。
     * @param controller 具体的控制器实例
     * @param provider 播放源信息
     */
    private fun resetViewForNewPlayer(
        controller: StatusBarViewController,
        provider: ProviderInfo?
    ) {
        val view = controller.lyricView
        view.setSong(null)
        view.setPlaying(false)
        controller.updateLyricStyle(LyricPrefs.getLyricStyle())
        view.updateVisibility()

        view.logoView.apply {
            val pkg = provider?.playerPackageName.orEmpty()
            this.activePackage = pkg
//
//            val cover =
//                if (pkg.isBlank()) {
//                    null
//                } else {
//                    NotificationCoverHelper.getLatestCoverFile(pkg)
//                }
//            this.coverFile = cover
//            controller.updateCoverThemeColors(cover)

            this.providerLogo = provider?.logo
        }
    }

    /**
     * 根据当前用户配置和样式决定翻译行的显示状态。
     * @param view 歌词视图
     * @param floating 悬浮窗视图需使用悬浮窗自己的文字样式配置（状态栏与悬浮窗的翻译开关相互独立）
     */
    private fun refreshTranslationVisibility(view: StatusBarLyric, floating: Boolean = false) {
        val textStyle =
            if (floating) LyricPrefs.floatingLyricStyle.packageStyle.text
            else LyricPrefs.activePackageStyle.text
        applyTranslationVisibility(view, textStyle)
    }

    /**
     * 按样式中的翻译开关与全局翻译开关应用翻译行显示状态。
     *
     * 供样式热更新时调用（隐藏翻译 / 仅显示翻译改动后无需等歌曲切换即可生效）。
     */
    fun applyTranslationVisibility(view: StatusBarLyric, textStyle: TextStyle) {
        view.updateDisplayTranslation(
            displayTranslation = isDisplayTranslation &&
                    !textStyle.isDisableTranslation &&
                    !textStyle.isTranslationOnly
        )
    }

    /**
     * 核心分发方法：在主线程遍历所有控制器并执行操作。
     * @param block 需要在每个控制器上执行的逻辑
     */
    private inline fun updateAllControllers(crossinline block: StatusBarViewController.() -> Unit) {
        StatusBarViewManager.forEachOnMainThread { controller ->
            runCatching {
                controller.block()
            }.onFailure { e ->
                YLog.error(TAG, "UI Update distribution error", e)
            }
        }
    }

    /**
     * 悬浮窗歌词分发方法。
     *
     * 悬浮窗视图由 [FloatingLyricController] 直接附加到 WindowManager，
     * 不在 [StatusBarViewManager] 的控制器集合中，因此需要单独分发。
     * 视图操作统一调度到主线程执行。
     *
     * @param block 需要在悬浮窗歌词视图上执行的逻辑
     */
    private fun updateFloatingLyric(block: (StatusBarLyric) -> Unit) {
        StatusBarViewManager.runOnMainThread {
            runCatching { FloatingLyricController.lyricViewOrNull()?.let(block) }
                .onFailure { e -> YLog.error(TAG, "Floating lyric update error", e) }
        }
    }

    /**
     * 专辑封面更新回调。
     * @param packageName 触发更新的播放器包名
     * @param coverFile 封面文件对象
     */
    override fun onCoverUpdated(packageName: String, coverFile: File) {
        if (packageName != activePackage) return
        updateCoverFile(coverFile)
    }

    private val coverScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var coverJob: Job? = null
    private var lastCoverSignature: String? = null

    private fun updateCoverFile(coverFile: File?) {
        StatusBarViewManager.runOnMainThread {
            coverJob?.cancel()
            coverJob = coverScope.launch {
                val signature = withContext(Dispatchers.IO) { coverFile?.let(CoverImages::key) }
                if (coverFile != null && signature == lastCoverSignature) return@launch
                lastCoverSignature = signature
                currentCoverFile = coverFile
                updateAllControllers {
                    lyricView.logoView.apply {
                        this.coverFile = coverFile
                        (strategy as? CoverStrategy)?.updateContent()
                    }
                    updateCoverThemeColors(coverFile)
                }

                updateFloatingLyric {
                    it.logoView.apply {
                        this.coverFile = coverFile
                        (strategy as? CoverStrategy)?.updateContent()
                    }
                }

                StatusBarViewManager.runOnMainThread {
                    FloatingLyricController.updateCoverThemeColors(coverFile)
                }
            }
        }
    }
}
