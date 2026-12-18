/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.systemui

import io.github.proify.lyricon.app.bridge.AppBridge.LyricGesturePrefs.PreviousSource
import io.github.proify.lyricon.xposed.systemui.hook.SystemMediaPreviousButtons
import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.util.Log
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.view.doOnAttach
import io.github.proify.android.extensions.deflate
import io.github.proify.android.extensions.json
import io.github.proify.android.extensions.safeEncode
import io.github.proify.lyricon.app.bridge.AppBridgeConstants
import io.github.proify.lyricon.app.bridge.LyriconBridge
import io.github.proify.lyricon.central.BridgeCentral
import io.github.proify.lyricon.subscriber.util.ScreenStateMonitor
import io.github.proify.lyricon.common.util.ViewHierarchyParser
import io.github.proify.lyricon.subscriber.ConnectionListener
import io.github.proify.lyricon.subscriber.LyriconFactory
import io.github.proify.lyricon.subscriber.LyriconSubscriber
import io.github.proify.lyricon.xposed.ModuleEntry
import io.github.proify.lyricon.xposed.hook.MediaPreviousHook
import io.github.proify.lyricon.xposed.hook.PackageHooker
import io.github.proify.lyricon.xposed.logger.YLog
import io.github.proify.lyricon.xposed.systemui.ai.translate.AiTranslator
import io.github.proify.lyricon.xposed.systemui.hook.OplusLockscreenMediaFavoriteHooker
import io.github.proify.lyricon.xposed.systemui.hook.StatusBarLyricTouchRouter
import io.github.proify.lyricon.xposed.systemui.hook.StatusBarColorMonitor
import io.github.proify.lyricon.xposed.systemui.hook.StatusBarDisableHooker
import io.github.proify.lyricon.xposed.systemui.hook.StatusBarViewResolver
import io.github.proify.lyricon.xposed.systemui.hook.ViewVisibilityTracker
import io.github.proify.lyricon.xposed.systemui.lyric.FavoriteVoiceAnnouncer
import io.github.proify.lyricon.xposed.systemui.lyric.LyricDataHub
import io.github.proify.lyricon.xposed.systemui.lyric.NeutronLyricWriteback
import io.github.proify.lyricon.xposed.systemui.lyric.LyricPrefs
import io.github.proify.lyricon.xposed.systemui.lyric.FloatingLyricController
import io.github.proify.lyricon.xposed.systemui.lyric.LyricViewController
import io.github.proify.lyricon.xposed.systemui.lyric.StatusBarViewController
import io.github.proify.lyricon.xposed.systemui.lyric.StatusBarViewManager
import io.github.proify.lyricon.xposed.systemui.util.CrashDetector
import io.github.proify.lyricon.xposed.systemui.util.NotificationCoverHelper
import io.github.proify.lyricon.xposed.systemui.util.SystemUIMediaUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * SystemUI Hook 入口对象
 * 负责状态栏视图注入、第三方逻辑初始化及跨进程通信绑定
 */
object SystemUIHooker : PackageHooker() {
    private const val TAG = "SystemUIHooker"

    private const val TEST_CRASH = false
    private const val INITIAL_SUBSCRIBER_RETRY_MS = 2_000L
    private const val MAX_SUBSCRIBER_RETRY_MS = 30_000L
    private var isSafeMode = false
    private var isAppCreated = false
    private var coreServiceDisabled = false
    private var userUnlockedReceiverRegistered = false
    private var subscriberReconnectJob: Job? = null
    private var subscriberRetryDelayMs = INITIAL_SUBSCRIBER_RETRY_MS

    var subscriber: LyriconSubscriber? = null
        private set

    private val mainCoroutineScope by lazy {
        CoroutineScope(Dispatchers.Main + SupervisorJob())
    }

    /** 系统信息区是否处于禁用状态（由 StatusBarDisableHooker 驱动） */
    private var currentSystemInfoDisabled = false
    private var appliedFloatingMode: Boolean? = null

    override fun onHook() {
        YLog.info(TAG, "onHook")

        if (!isMainProcess()) {
            YLog.info(TAG, "Not main process, do nothing")
            return
        }

        // SystemUIApplication can start notification services inside onCreate(). Install
        // these hooks before proceeding into it so we retain the registered listener.
        runCatching {
            io.github.proify.lyricon.xposed.systemui.lyric.ImmersiveNotificationCover.initialize(module, classLoader)
        }.onFailure { Log.w("ImmersiveCover", "Cannot initialize media notification artwork hooks", it) }

        doOnAppCreated {
            io.github.proify.lyricon.xposed.systemui.lyric.ImmersiveNotificationCover.attach(it)
            if (isAppCreated) {
                YLog.info(TAG, "App already created, do nothing")
                return@doOnAppCreated
            }
            isAppCreated = true
            YLog.info(TAG, "App created ")
            onPreLoad()
        }
    }

    /**
     * 应用创建前的准备工作，包含崩溃检测逻辑
     */
    private fun onPreLoad() {
        YLog.info(TAG, "onPreLoad")

        val context = appContext
        if (context == null) {
            YLog.info(TAG, "App context not available")
            return
        }

        runCatching {
            CrashDetector.getInstance(context).apply {
                record()
                // 检测到多次连续崩溃时进入安全模式，停止后续注入
                if (isContinuousCrash()) {
                    isSafeMode = true
                    YLog.error(TAG, "检测到连续崩溃，已停止hook")
                }
                if (isSafeMode) reset()
            }
        }.onFailure {
            YLog.warning(TAG, "CrashDetector unavailable during startup: ${it.message}")
        }

        initCrashDataChannel()
        if (!isSafeMode) {
            onAppCreate()
        } else {
            YLog.info(TAG, "Safe mode enabled, app create skipped")
        }
    }

    private fun onAppCreate() {
        YLog.info(TAG, "onAppCreate")
        val context = appContext
        if (context == null) {
            YLog.info(TAG, "App context not available")
            return
        }

        runCatching { ScreenStateMonitor.initialize(context) }
            .onFailure { YLog.error(TAG, "ScreenStateMonitor init failed", it) }
        runCatching { StatusBarLyricTouchRouter.initialize(module) }
            .onFailure { YLog.error(TAG, "StatusBarLyricTouchRouter init failed", it) }
        runCatching { ViewVisibilityTracker.initialize(module, classLoader) }
            .onFailure { YLog.error(TAG, "ViewVisibilityTracker init failed", it) }
        runCatching { StatusBarColorMonitor.initialize(module, classLoader) }
            .onFailure { YLog.error(TAG, "StatusBarColorMonitor init failed", it) }

        StatusBarViewResolver.subscribe {
            YLog.info(TAG, "New status bar view resolved ")
            addStatusBarView(it)
        }
        // 尽早安装状态栏布局 Hook，避免重启冷启动阶段漏掉早期 status_bar 布局加载
        StatusBarViewResolver.init(module, context)

        initialize()
    }

    /**
     * 在App onCreate完成时进行各类辅助工具和监控器的初始化
     */
    private fun initialize() {
        YLog.info(TAG, "onInit")
        val context = appContext ?: return

        runCatching { io.github.proify.lyricon.xposed.systemui.hook.CleartextHostPolicy.initialize(module) }
            .onFailure { YLog.error(TAG, "CleartextHostPolicy init failed", it) }
        runCatching { installMediaPreviousInterception(context) }
            .onFailure { YLog.error(TAG, "installMediaPreviousInterception failed", it) }
        // OplusMediaFavoriteHooker.initialize(module, classLoader) // 控制中心小卡片爱心暂不启用
        runCatching { OplusLockscreenMediaFavoriteHooker.initialize(module, classLoader, context) }
            .onFailure { YLog.error(TAG, "OplusLockscreenMediaFavoriteHooker init failed", it) }
        runCatching { NotificationCoverHelper.initialize() }
            .onFailure { YLog.error(TAG, "NotificationCoverHelper init failed", it) }
        initDataChannel()

        // 提前初始化歌词控制器：必须在播放器数据到达前完成 LyricDataHub 监听注册
        LyricViewController.initialize()

        initLyriconService()

        runCatching {
            StatusBarDisableHooker.inject(module, classLoader)
            StatusBarDisableHooker.addListener(object :
                StatusBarDisableHooker.OnStatusBarDisableListener {
                override fun onDisableStateChanged(shouldHide: Boolean, animate: Boolean) {
                    if (currentSystemInfoDisabled == shouldHide) return
                    currentSystemInfoDisabled = shouldHide
                    applyLyricMode()
                }
            })
        }.onFailure { YLog.error(TAG, "StatusBarDisableHooker init failed", it) }

        runCatching {
            FloatingLyricController.initialize(context, LyricPrefs.floatingLyricStyle)
        }.onFailure { YLog.error(TAG, "FloatingLyricController init failed", it) }
        applyLyricMode()

        runCatching { AiTranslator.init(context) }
            .onFailure { YLog.error(TAG, "AiTranslator init failed", it) }
        runCatching { FavoriteVoiceAnnouncer.importLegacySettings(context) }
            .onFailure { YLog.error(TAG, "FavoriteVoiceAnnouncer init failed", it) }
        runCatching { SystemUIMediaUtils.init(context) }
            .onFailure { YLog.error(TAG, "SystemUIMediaUtils init failed", it) }

        registerUserUnlockedReceiver(context)
        scheduleStartupRecovery(context)
    }

    private fun initLyriconService() {
        val context = appContext ?: return
        NeutronLyricWriteback.initialize(context)

        coreServiceDisabled = readCoreServiceDisabled()

        if (!coreServiceDisabled) {
            BridgeCentral.initialize(context)
            BridgeCentral.sendBootCompleted()
        } else {
            YLog.info(TAG, "已禁用内置中心服务")
        }

        val subscriber = LyriconFactory.createSubscriber(context)
        this.subscriber = subscriber
        LyricDataHub.bindSubscriber(subscriber)

        subscriber.subscribeActivePlayer(LyricDataHub)

        subscriber.addConnectionListener(object : ConnectionListener {
            override fun onConnected(subscriber: LyriconSubscriber) {
                YLog.info(TAG, "lyriconSubscriber onConnected")
                resetSubscriberReconnect()
            }

            override fun onReconnected(subscriber: LyriconSubscriber) {
                YLog.info(TAG, "lyriconSubscriber onReconnected")
                resetSubscriberReconnect()
            }

            override fun onDisconnected(subscriber: LyriconSubscriber) {
                YLog.info(TAG, "lyriconSubscriber onDisconnected")
                scheduleSubscriberReconnect()
            }

            override fun onConnectTimeout(subscriber: LyriconSubscriber) {
                YLog.info(TAG, "lyriconSubscriber onConnectTimeout")
                scheduleSubscriberReconnect()
            }
        })
        mainCoroutineScope.launch {
            delay(500)
            subscriber.register()
        }
    }

    private fun readCoreServiceDisabled(): Boolean = runCatching {
        ModuleEntry.instance.getRemotePreferences("default")
            .getBoolean("core_service_disable", false)
    }.onFailure {
        YLog.warning(TAG, "Failed to read core_service_disable, defaulting to false: ${it.message}")
    }.getOrDefault(false)

    private fun resetSubscriberReconnect() {
        subscriberRetryDelayMs = INITIAL_SUBSCRIBER_RETRY_MS
        subscriberReconnectJob?.cancel()
        subscriberReconnectJob = null
    }

    private fun scheduleSubscriberReconnect() {
        if (subscriberReconnectJob?.isActive == true) return
        val delayMs = subscriberRetryDelayMs
        subscriberRetryDelayMs = (subscriberRetryDelayMs * 2).coerceAtMost(MAX_SUBSCRIBER_RETRY_MS)
        subscriberReconnectJob = mainCoroutineScope.launch {
            delay(delayMs)
            subscriberReconnectJob = null
            YLog.info(TAG, "Retrying lyriconSubscriber registration after ${delayMs}ms")
            subscriber?.register()
        }
    }

    private fun registerUserUnlockedReceiver(context: Context) {
        if (userUnlockedReceiverRegistered) return
        userUnlockedReceiverRegistered = true
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                if (intent?.action != Intent.ACTION_USER_UNLOCKED) return
                YLog.info(TAG, "ACTION_USER_UNLOCKED received, refreshing preferences and bridge")
                onUserUnlocked(context)
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                context.applicationContext,
                receiver,
                IntentFilter(Intent.ACTION_USER_UNLOCKED),
                ContextCompat.RECEIVER_EXPORTED
            )
        }.onFailure {
            YLog.error(TAG, "Failed to register ACTION_USER_UNLOCKED receiver", it)
        }
    }

    private fun isUserUnlocked(context: Context): Boolean = runCatching {
        context.getSystemService(UserManager::class.java)?.isUserUnlocked ?: true
    }.getOrDefault(true)

    private fun scheduleStartupRecovery(context: Context) {
        mainCoroutineScope.launch {
            delay(1_500)
            if (StatusBarViewManager.controllers.isEmpty()) {
                StatusBarViewResolver.discoverExisting(context)
            }
            delay(3_500)
            if (StatusBarViewManager.controllers.isEmpty()) {
                StatusBarViewResolver.discoverExisting(context)
            }
            if (isUserUnlocked(context)) {
                refreshPreferencesAndViews(context, reprocessSong = false)
                if (!coreServiceDisabled) {
                    BridgeCentral.sendBootCompleted()
                }
            }
        }
    }

    private fun onUserUnlocked(context: Context) {
        runCatching { Directory.initialize(context) }
        coreServiceDisabled = readCoreServiceDisabled()
        if (!coreServiceDisabled) {
            BridgeCentral.initialize(context)
            BridgeCentral.sendBootCompleted()
        }
        resetSubscriberReconnect()
        subscriber?.register()
        refreshPreferencesAndViews(context, reprocessSong = true)
    }

    private fun refreshPreferencesAndViews(context: Context, reprocessSong: Boolean) {
        StatusBarViewManager.runOnMainThread {
            LyricPrefs.reloadAllPrefs()
            runCatching { OplusLockscreenMediaFavoriteHooker.onPreferenceChanged() }
            if (StatusBarViewManager.controllers.isEmpty()) {
                StatusBarViewResolver.discoverExisting(context)
            }
            val lyricStyle = LyricPrefs.getLyricStyle()
            StatusBarViewManager.forEach {
                it.checkLyricViewExists()
                it.updateLyricStyle(lyricStyle)
            }
            FloatingLyricController.updateLyricStyle(LyricPrefs.floatingLyricStyle)
            applyLyricMode()
        }
        if (reprocessSong) {
            LyricDataHub.reprocessCurrentSong()
        }
    }

    private fun initDataChannel() {
        val context = appContext ?: return
        LyriconBridge.routing(context) {
            onQuery(io.github.proify.lyricon.app.bridge.ImmersiveLyricsContract.ROUTE) {
                reply(Bundle().apply {
                    putParcelable("endpoint", io.github.proify.lyricon.xposed.systemui.lyric.ImmersiveLyricsEndpoint.messenger(context))
                })
            }
            onQuery(io.github.proify.lyricon.lyric.ai.translate.TranslationLibraryContract.ROUTE) {
                reply(Bundle().apply { putParcelable("endpoint", AiTranslator.libraryMessenger()) })
            }
            onCommand(AppBridgeConstants.REQUEST_HIGHLIGHT_VIEW) {
                val id = it.getString("id")
                YLog.info(TAG, "App requested view highlight id: ")

                StatusBarViewManager.forEachOnMainThread { it.highlightView(id) }
            }

            onQuery(AppBridgeConstants.REQUEST_VIEW_TREE) {
                YLog.info(TAG, "App requested view tree")

                val controller = StatusBarViewManager.controllers.firstOrNull() ?: return@onQuery

                val data =
                    json.safeEncode(ViewHierarchyParser.buildNodeTree(controller.statusBarView))
                        .toByteArray(Charsets.UTF_8)
                        .deflate()

                YLog.info(TAG, "View tree reply data: ")

                reply(Bundle().apply {
                    putByteArray("result", data)
                })
            }

            onCommand(AppBridgeConstants.REQUEST_CLEAR_TRANSLATION_DB) {
                AiTranslator.clearCache { LyricDataHub.reprocessCurrentSong() }
            }

            onCommand(AppBridgeConstants.REQUEST_UPDATE_LYRIC_MODE) { data ->
                handleLyricModeUpdate(data)
            }

            onCommand(AppBridgeConstants.REQUEST_UPDATE_LYRIC_STYLE) { data ->
                if (data.getBoolean(AppBridgeConstants.EXTRA_LYRIC_MODE_ONLY)) {
                    handleLyricModeUpdate(data)
                    return@onCommand
                }
                YLog.info(TAG, "App requested lyric style update")

                StatusBarViewManager.runOnMainThread {
                    LyricPrefs.reloadAllPrefs()
                    if (data.containsKey("lyric_style_base_width")) {
                        LyricPrefs.baseStyle.loadWidths(data.keySet().associateWith { data.getFloat(it) })
                    }
                    // 刷新状态栏歌词样式（含宽度、边距等布局参数）
                    StatusBarViewManager.forEach {
                        it.updateLyricStyle(LyricPrefs.getLyricStyle())
                    }
                    FloatingLyricController.updateLyricStyle(LyricPrefs.floatingLyricStyle)
                    applyLyricMode()
                }
                // 展示层加工（隐藏翻译/仅显示翻译、繁简、屏蔽词等）随样式变更重跑
                LyricDataHub.reprocessCurrentSong()
            }
        }
    }

    private fun handleLyricModeUpdate(data: Bundle) {
        StatusBarViewManager.runOnMainThread {
            LyricPrefs.reloadFloatingPrefs()
            LyricPrefs.reloadBasePrefs()
            LyricPrefs.applyModeSnapshot(
                if (data.containsKey(AppBridgeConstants.EXTRA_FLOATING_MODE))
                    data.getBoolean(AppBridgeConstants.EXTRA_FLOATING_MODE) else null,
                if (data.containsKey(AppBridgeConstants.EXTRA_LYRICS_ENABLED))
                    data.getBoolean(AppBridgeConstants.EXTRA_LYRICS_ENABLED) else null
            )
            applyLyricMode()
        }
    }

    /**
     * 将自定义控制器绑定到状态栏视图
     */
    private fun addStatusBarView(view: ViewGroup) {
        view.doOnAttach {
            val target = view.rootView as? ViewGroup ?: return@doOnAttach
            StatusBarViewManager.pruneDetached(except = target)

            val existing = StatusBarViewManager.findByRoot(target)
            if (existing != null) {
                YLog.info(TAG, "Status bar reinflated on existing root, refreshing controller")
                existing.onStatusBarReinflated(LyricPrefs.getLyricStyle())
            } else {
                val controller = StatusBarViewController(target, LyricPrefs.getLyricStyle())
                StatusBarViewManager.add(controller)
            }

            // 控制器创建时机晚于 applyLyricMode 的首次执行，需在此补一次以继承当前显示模式
            applyLyricMode()

            val isFirst = StatusBarViewManager.controllers.size == 1
            if (isFirst) {
                if (TEST_CRASH) target.postDelayed({ error("test crash") }, 3000)
            }
        }
    }

    /**
     * 初始化崩溃相关的通信频道
     */
    private fun initCrashDataChannel() {
        val context = appContext ?: return
        LyriconBridge.routing(context) {
            onQuery(AppBridgeConstants.REQUEST_CHECK_SAFE_MODE) {
                reply(Bundle().apply {
                    putBoolean("result", isSafeMode)
                })
            }
        }
    }

    /**
     * 根据「悬浮窗歌词」开关与系统信息区禁用状态，切换歌词显示位置。
     *
     * 悬浮窗模式下状态栏歌词整体隐藏，反之亦然。
     */
    fun applyLyricMode() {
        StatusBarViewManager.runOnMainThread {
            val useFloatingLyric = LyricPrefs.floatingBaseStyle.manualFloatingLyricEnabled
            val lyricsEnabled = LyricPrefs.baseStyle.lyricsEnabled
            if (appliedFloatingMode != useFloatingLyric) {
                // Prepare the destination's text and position before making its window visible.
                LyricDataHub.refreshDisplayForMode()
                appliedFloatingMode = useFloatingLyric
            }
            YLog.info(
                TAG,
                "applyLyricMode useFloating=$useFloatingLyric " +
                        "systemInfoDisabled=$currentSystemInfoDisabled " +
                        "controllers=${StatusBarViewManager.controllers.size}"
            )
            FloatingLyricController.onFloatingLyricModeChanged(useFloatingLyric && lyricsEnabled)
            val shouldHideStatusBarLyric = !lyricsEnabled || currentSystemInfoDisabled || useFloatingLyric
            StatusBarViewManager.forEach {
                it.onDisableStateChanged(shouldHideStatusBarLyric)
            }
            Log.i("LyriconGesture", "Applied mode floating=$useFloatingLyric enabled=$lyricsEnabled " +
                "floatingShown=${FloatingLyricController.lyricViewOrNull()?.isShown} " +
                "statusBarShown=${StatusBarViewManager.controllers.count { it.lyricView.isShown }}")
        }
    }

    private fun installMediaPreviousInterception(context: Context) {
        val mainHandler = Handler(Looper.getMainLooper())
        val triggerFavoriteToggle: () -> Unit = {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                FavoriteVoiceAnnouncer.toggleCurrent(context)
            } else {
                mainHandler.post { FavoriteVoiceAnnouncer.toggleCurrent(context) }
            }
        }

        SystemMediaPreviousButtons.install(module, context, triggerFavoriteToggle)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                if (intent?.action != MediaPreviousHook.ACTION_TOGGLE_FAVORITE_MEDIA_KEY) return
                if (!LyricPrefs.replacesPrevious(PreviousSource.BLUETOOTH)) return
                YLog.info(TAG, "Received external Previous->Favorite toggle broadcast")
                triggerFavoriteToggle()
            }
        }
        val filter = IntentFilter(MediaPreviousHook.ACTION_TOGGLE_FAVORITE_MEDIA_KEY)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(
                    receiver,
                    filter,
                    Manifest.permission.MEDIA_CONTENT_CONTROL,
                    null,
                    Context.RECEIVER_EXPORTED,
                )
            } else {
                @Suppress("DEPRECATION")
                context.registerReceiver(
                    receiver,
                    filter,
                    Manifest.permission.MEDIA_CONTENT_CONTROL,
                    null,
                )
            }
        }.onFailure {
            YLog.error(TAG, "Failed to register external favorite toggle receiver", it)
        }
    }
}
