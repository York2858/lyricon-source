/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.systemui.lyric

import android.content.SharedPreferences
import android.util.Log
import io.github.proify.lyricon.app.bridge.AppBridge
import io.github.proify.lyricon.app.bridge.AppBridge.LyricGesturePrefs
import io.github.proify.lyricon.common.StateSharedPreferences
import io.github.proify.lyricon.common.util.safe
import io.github.proify.lyricon.lyric.style.BasicStyle
import io.github.proify.lyricon.lyric.style.LyricStyle
import io.github.proify.lyricon.lyric.style.PackageStyle
import io.github.proify.lyricon.lyric.style.TextStyle
import io.github.proify.lyricon.xposed.ModuleEntry
import io.github.proify.lyricon.xposed.systemui.SystemUIHooker
import io.github.proify.lyricon.xposed.systemui.hook.OplusLockscreenMediaFavoriteHooker
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 歌词样式偏好管理器
 *
 * 负责管理基础样式、默认包样式以及各应用独立包样式的偏好数据。
 * 通过 [StateSharedPreferences] 追踪偏好变更，支持热更新样式配置。
 * 缓存偏好实例和包样式对象，避免重复创建。
 */
object LyricPrefs {
    private const val TAG = "LyricPrefs"

    /** 偏好实例缓存，Key 为偏好文件名，Value 为对应的 StateSharedPreferences */
    private val prefsCache = ConcurrentHashMap<String, StateSharedPreferencesWrapper>()

    /** 包样式缓存，Key 为包名，Value 为带自动更新机制的 PackageStyle 包装 */
    private val packageStyleCache = ConcurrentHashMap<String, PackageStyleCache>()

    /** 防止多线程（如后台加工流水线与主线程热更新）并发读写同一 Style 对象 */
    private val styleLock = Any()

    /** 当前前台应用包名，用于确定生效的包样式 */
    @Volatile
    var activePackageName: String? = null

    /**
     * 全局偏好变更监听器，触发时刷新歌词视图配置。
     *
     * 注意：远程偏好的变更回调运行在 Binder 线程，必须经由 [LyricViewController.applyConfigurationUpdate]
     * 内部的主线程分发执行视图操作，不能在此直接触碰 View。
     */
    private val globalSharedPreferenceChangeListener: SharedPreferences.OnSharedPreferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == AppBridge.MusicTagPrefs.KEY_DEFAULT_COMPONENT) return@OnSharedPreferenceChangeListener
            StatusBarViewManager.runOnMainThread {
                if (key == LyricGesturePrefs.KEY_LOCKSCREEN_FAVORITE_ENABLED || key == null) {
                    OplusLockscreenMediaFavoriteHooker.onPreferenceChanged()
                    if (key != null) return@runOnMainThread
                }
                if (key != BasicStyle.KEY_FLOATING_MODE && key != BasicStyle.KEY_LYRICS_ENABLED) {
                    scheduleConfigurationUpdate(key)
                }
                SystemUIHooker.applyLyricMode()
            }
        }

    /** 需要重新加工歌词数据的偏好键；其余键只影响展示，直接复用已有数据。 */
    private val dataProcessingKeys = setOf(
        "lyric_style_base_blocked_words_regex",
        "lyric_style_base_chinese_conversion_mode",
        "ai_translation_google_fallback",
        "ai_translation_google_url",
        "ai_translation_bing_fallback",
        "ai_translation_bing_url",
        TextStyle.KEY_AI_TRANSLATION_ENABLED,
        TextStyle.KEY_AI_TRANSLATION_TARGET_LANGUAGE,
        TextStyle.KEY_AI_TRANSLATION_TARGET_LANGUAGE_CODE,
        TextStyle.KEY_AI_TRANSLATION_PROMPT,
        TextStyle.KEY_AI_TRANSLATION_IGNORE_CHINESE,
        TextStyle.KEY_TEXT_TRANSLATION_ONLY,
    )

    /** 连续拖动滑块时合并配置更新，避免反复取消、重启加工流水线。 */
    private const val CONFIG_UPDATE_DEBOUNCE_MS = 150L
    private var pendingConfigUpdate = false
    private var pendingDataProcessing = false

    private val configUpdateTask = Runnable {
        pendingConfigUpdate = false
        val reprocessData = pendingDataProcessing
        pendingDataProcessing = false
        LyricViewController.applyConfigurationUpdate(
            getLyricStyle(),
            reprocessData = reprocessData
        )
    }

    /** 合并 150 ms 内的配置变更；期间只要有一个数据键变化就重走加工。 */
    private fun scheduleConfigurationUpdate(key: String?) {
        if (key == null || key in dataProcessingKeys) pendingDataProcessing = true
        if (pendingConfigUpdate) return
        pendingConfigUpdate = true
        StatusBarViewManager.mainHandler.postDelayed(
            configUpdateTask,
            CONFIG_UPDATE_DEBOUNCE_MS
        )
    }

    /* ---------------- base style ---------------- */

    /** 基础样式偏好（全局生效） */
    var baseStylePrefs: StateSharedPreferences =
        createPrefs(AppBridge.LyricStylePrefs.PREF_NAME_BASE)
        private set

    fun reloadBasePrefs() {
        synchronized(styleLock) {
            baseStylePrefs = refreshPrefs(AppBridge.LyricStylePrefs.PREF_NAME_BASE)
            baseStylePrefs.reload()
            baseStyle.load(baseStylePrefs)
        }
    }

    /**
     * 强制重新加载全部远程偏好（基础样式、悬浮窗样式、包管理器及全部已缓存包样式）。
     *
     * 用于设备重启解锁（Direct Boot -> Unlocked）或收到样式刷新指令时，
     * 防止早期启动读取到空快照/默认值后长期缓存不更新。
     */
    fun reloadAllPrefs() {
        synchronized(styleLock) {
            reloadBasePrefs()
            reloadFloatingPrefs()
            refreshPrefs(AppBridge.LyricStylePrefs.PREF_NAME_PACKAGE_MANAGER)
            refreshPrefs(getPackagePrefName(AppBridge.LyricStylePrefs.DEFAULT_PACKAGE_NAME))
            if (defaultPackageStyleInitialized) {
                defaultPackageStylePrefs.reload()
                defaultPackageStyle.load(defaultPackageStylePrefs)
            }
            packageStyleCache.keys.toList().forEach { pkg ->
                refreshPrefs(getPackagePrefName(pkg))
                packageStyleCache[pkg]?.getStyle()
            }
        }
    }

    /** 基础样式，访问时自动检测变更并重新加载 */
    val baseStyle: BasicStyle = BasicStyle().apply {
        load(baseStylePrefs)
    }
        get() = synchronized(styleLock) {
            if (baseStylePrefs.hasChanged()) {
                baseStylePrefs.reload()
                field.load(baseStylePrefs)
            }
            field
        }

    /* ---------------- default package style ---------------- */

    @Volatile
    private var defaultPackageStyleInitialized = false

    /** 默认包样式偏好，未匹配到特定应用时使用 */
    private val defaultPackageStylePrefs: StateSharedPreferences by lazy {
        getPackagePrefs(
            AppBridge.LyricStylePrefs.DEFAULT_PACKAGE_NAME
        )
    }

    /** 默认包样式，访问时自动检测变更并重新加载 */
    val defaultPackageStyle: PackageStyle = PackageStyle().apply {
        load(defaultPackageStylePrefs)
        defaultPackageStyleInitialized = true
    }
        get() = synchronized(styleLock) {
            if (defaultPackageStylePrefs.hasChanged()) {
                defaultPackageStylePrefs.reload()
                field.load(defaultPackageStylePrefs)
            }
            field
        }

    /* ---------------- floating base style ---------------- */

    /** 悬浮窗基础样式偏好 */
    private var floatingBaseStylePrefs: StateSharedPreferences =
        createPrefs(AppBridge.LyricStylePrefs.PREF_NAME_FLOATING_BASE_STYLE)

    /** 悬浮窗基础样式缓存是否需要强制重载 */
    @Volatile
    private var floatingBaseStyleDirty = false

    /** 悬浮窗基础样式，访问时自动检测变更并重新加载 */
    val floatingBaseStyle: BasicStyle = BasicStyle().apply {
        load(floatingBaseStylePrefs)
    }
        get() = synchronized(styleLock) {
            if (floatingBaseStyleDirty || floatingBaseStylePrefs.hasChanged()) {
                floatingBaseStylePrefs.reload()
                field.load(floatingBaseStylePrefs)
                floatingBaseStyleDirty = false
            }
            field
        }

    /* ---------------- floating package style ---------------- */

    /** 悬浮窗包样式偏好 */
    private var floatingPackageStylePrefs: StateSharedPreferences =
        createPrefs(AppBridge.LyricStylePrefs.PREF_NAME_FLOATING_PACKAGE_STYLE)

    /** 悬浮窗包样式缓存是否需要强制重载 */
    @Volatile
    private var floatingPackageStyleDirty = false

    /** 悬浮窗包样式，访问时自动检测变更并重新加载 */
    val floatingPackageStyle: PackageStyle = PackageStyle().apply {
        loadFloating(floatingPackageStylePrefs)
    }
        get() = synchronized(styleLock) {
            if (floatingPackageStyleDirty || floatingPackageStylePrefs.hasChanged()) {
                floatingPackageStylePrefs.reload()
                field.loadFloating(floatingPackageStylePrefs)
                floatingPackageStyleDirty = false
            }
            field
        }

    /**
     * 强制重新加载悬浮窗相关偏好。
     *
     * 刷新远程数据时复用包装器并解绑旧监听，避免每次切换都增加一个永久监听。
     */
    fun reloadFloatingPrefs() {
        synchronized(styleLock) {
            floatingBaseStylePrefs =
                refreshPrefs(AppBridge.LyricStylePrefs.PREF_NAME_FLOATING_BASE_STYLE)
            floatingPackageStylePrefs =
                refreshPrefs(AppBridge.LyricStylePrefs.PREF_NAME_FLOATING_PACKAGE_STYLE)
            floatingBaseStyleDirty = true
            floatingPackageStyleDirty = true
        }
    }

    /** Apply the committed command target after refreshing the remote preference snapshot. */
    fun applyModeSnapshot(floatingMode: Boolean?, lyricsEnabled: Boolean?) {
        floatingMode?.let { floatingBaseStyle.manualFloatingLyricEnabled = it }
        lyricsEnabled?.let { baseStyle.lyricsEnabled = it }
    }

    /** 悬浮窗完整样式 */
    val floatingLyricStyle: LyricStyle
        get() = LyricStyle(floatingBaseStyle, floatingPackageStyle)

    /* ---------------- package manager ---------------- */

    /** 包管理器偏好（存储已启用包列表） */
    private val packageStyleManagerPrefs: StateSharedPreferences =
        createPrefs(AppBridge.LyricStylePrefs.PREF_NAME_PACKAGE_MANAGER)
        get() {
            return field.ensureLatest()
        }

    /** 当前生效的包样式：优先使用 activePackageName 对应的样式，否则回退到默认样式 */
    val activePackageStyle: PackageStyle
        get() = run {
            val pkg = activePackageName
            if (pkg != null && isPackageEnabled(pkg)) {
                getPackageStyle(pkg)
            } else {
                defaultPackageStyle
            }
        }

    /**
     * 检查指定包是否启用独立样式
     *
     * @param packageName 目标应用包名
     * @return true 表示该应用有独立样式配置
     */
    private fun isPackageEnabled(packageName: String): Boolean {
        packageStyleManagerPrefs.ensureLatest()
        return runCatching {
            packageStyleManagerPrefs
                .getStringSet(
                    AppBridge.LyricStylePrefs.KEY_ENABLED_PACKAGES,
                    emptySet()
                )
                ?.contains(packageName) ?: false
        }.getOrDefault(false)
    }

    /* ---------------- prefs cache ---------------- */

    /** 根据包名生成对应的偏好文件名 */
    private fun getPackagePrefName(packageName: String): String =
        AppBridge.LyricStylePrefs.getPackageStylePrefName(packageName)

    /**
     * 获取包对应的偏好实例（带缓存）
     *
     * @param packageName 应用包名
     * @return 该包的 StateSharedPreferences 实例
     */
    private fun getPackagePrefs(packageName: String): StateSharedPreferences {
        val prefName = getPackagePrefName(packageName)
        return createPrefs(prefName)
    }

    /**
     * 创建远程偏好包装实例，注册全局变更监听。
     *
     * 启动极早期（如 Direct Boot 阶段）若远程偏好暂不可用，降级为空偏好占位，
     * 避免触发 LyricPrefs 单例初始化异常；后续解锁或刷新时由 [refreshPrefs] 替换。
     *
     * @param name 偏好文件名
     * @return 封装了远程 SharedPreferences 的 StateSharedPreferences 实例
     */
    @Synchronized
    private fun createPrefs(name: String): StateSharedPreferencesWrapper = prefsCache.getOrPut(name) {
        val remote = fetchRemotePreferencesOrNull(name)
        StateSharedPreferencesWrapper(
            remote ?: EmptySharedPreferences,
            globalSharedPreferenceChangeListener
        )
    }

    @Synchronized
    private fun refreshPrefs(name: String): StateSharedPreferences {
        val existing = createPrefs(name)
        val remote = fetchRemotePreferencesOrNull(name)
        if (remote != null) {
            existing.replacePreferences(remote)
        }
        return existing
    }

    private fun fetchRemotePreferencesOrNull(name: String): SharedPreferences? =
        runCatching { ModuleEntry.instance.getRemotePreferences(name) }
            .onFailure { Log.w(TAG, "Failed to load remote preferences: $name", it) }
            .getOrNull()

    /* ---------------- package style cache ---------------- */

    /**
     * 包样式缓存项
     *
     * 封装偏好实例和对应的样式对象，访问时自动检测变更并重新加载
     */
    private class PackageStyleCache(
        private val prefs: StateSharedPreferences,
        private val style: PackageStyle
    ) {
        /**
         * 获取最新的包样式
         *
         * @return 已根据偏好状态同步的最新样式
         */
        @Synchronized
        fun getStyle(): PackageStyle {
            if (prefs.hasChanged()) {
                prefs.reload()
                style.load(prefs)
            }
            return style
        }
    }

    /**
     * 获取指定包的样式（带缓存，自动更新）
     *
     * @param packageName 目标应用包名
     * @return 该包对应的 PackageStyle 实例
     */
    fun getPackageStyle(packageName: String): PackageStyle {
        return packageStyleCache.getOrPut(packageName) {
            val prefs = getPackagePrefs(packageName)
            val style = PackageStyle().apply {
                load(prefs)
            }
            PackageStyleCache(prefs, style)
        }.getStyle()
    }

    /* ---------------- lyric style ---------------- */

    /**
     * 构建完整的歌词样式
     *
     * 组合基础样式与包样式，基础样式提供全局默认值，包样式提供应用级覆盖。
     *
     * @param packageName 目标应用包名，为空时使用当前活跃包样式
     * @return 合并后的 LyricStyle 实例
     */
    fun getLyricStyle(packageName: String? = null): LyricStyle {
        if (packageName.isNullOrBlank()) {
            return LyricStyle(baseStyle, activePackageStyle)
        }
        return LyricStyle(
            baseStyle,
            getPackageStyle(packageName)
        )
    }

    /* ---------------- gesture control ---------------- */

    /** 是否启用状态栏歌词手势控制 */
    val gestureEnabled: Boolean
        get() = baseStylePrefs.getBoolean(
            LyricGesturePrefs.KEY_ENABLED,
            LyricGesturePrefs.DEFAULT_ENABLED
        )

    /** 是否启用震动反馈(手势识别时震动) */
    val gestureHapticEnabled: Boolean
        get() = baseStylePrefs.getBoolean(
            LyricGesturePrefs.KEY_HAPTIC,
            LyricGesturePrefs.DEFAULT_HAPTIC
        )

    fun replacesPrevious(source: LyricGesturePrefs.PreviousSource): Boolean =
        LyricGesturePrefs.replacesPrevious(baseStylePrefs, source)

    val lockscreenFavoriteEnabled: Boolean
        get() = baseStylePrefs.getBoolean(
            LyricGesturePrefs.KEY_LOCKSCREEN_FAVORITE_ENABLED,
            LyricGesturePrefs.DEFAULT_LOCKSCREEN_FAVORITE_ENABLED,
        )

    /** 点击喜爱 / 取消喜爱时是否播报语音 */
    val favoriteVoiceAnnounce: Boolean
        get() = baseStylePrefs.getBoolean(
            LyricGesturePrefs.KEY_FAVORITE_VOICE_ANNOUNCE,
            LyricGesturePrefs.DEFAULT_FAVORITE_VOICE_ANNOUNCE
        )

    /** 喜爱成功时的语音播报文字 */
    val favoriteVoiceAddedText: String
        get() = favoriteVoiceText(
            LyricGesturePrefs.KEY_FAVORITE_VOICE_ADDED_TEXT,
            LyricGesturePrefs.DEFAULT_FAVORITE_VOICE_ADDED_TEXT,
        )

    /** 取消喜爱时的语音播报文字 */
    val favoriteVoiceRemovedText: String
        get() = favoriteVoiceText(
            LyricGesturePrefs.KEY_FAVORITE_VOICE_REMOVED_TEXT,
            LyricGesturePrefs.DEFAULT_FAVORITE_VOICE_REMOVED_TEXT,
        )

    /** 喜爱语音播报音量（0..100） */
    val favoriteVoiceVolumePercent: Int
        get() = baseStylePrefs.getInt(
            LyricGesturePrefs.KEY_FAVORITE_VOICE_VOLUME,
            LyricGesturePrefs.DEFAULT_FAVORITE_VOICE_VOLUME,
        ).coerceIn(0, 100)

    private fun favoriteVoiceText(key: String, default: String): String =
        baseStylePrefs.getString(key, null)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: default

    /**
     * 读取指定手势对应的动作 ID,不存在或内容异常时返回 [default]
     *
     * @param key [LyricGesturePrefs.KEY_SWIPE_LEFT] 等手势偏好键
     * @param default 默认动作 ID
     */
    fun gestureAction(key: String, default: Int): Int =
        baseStylePrefs.getInt(key, default)

    /* ---------------- helper classes ---------------- */

    /**
     * [StateSharedPreferences] 的实现类
     *
     * 封装系统 [SharedPreferences] 并添加变更追踪能力，
     * 当远程偏好发生变化时标记 [isChanged]，并转发给外部监听器
     */
    internal class StateSharedPreferencesWrapper(
        rawPrefs: SharedPreferences,
        private val orderPrefChangeListener: SharedPreferences.OnSharedPreferenceChangeListener
    ) : StateSharedPreferences {

        /**
         * App 侧数值型配置统一以字符串写入（见 TypedInputPreference），
         * 此处包裹 SafePreferences 以容错读取，避免类型不匹配导致配置（如宽度）不生效。
         */
        @Volatile private var prefs: SharedPreferences = rawPrefs.safe()

        /** 偏好是否已变更的标记 */
        private val isChanged = AtomicBoolean(false)

        private val changeListener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
            isChanged.set(true)
            orderPrefChangeListener.onSharedPreferenceChanged(p, key)
        }

        init {
            prefs.registerOnSharedPreferenceChangeListener(changeListener)
        }

        fun replacePreferences(rawPrefs: SharedPreferences) {
            prefs.unregisterOnSharedPreferenceChangeListener(changeListener)
            prefs = rawPrefs.safe()
            prefs.registerOnSharedPreferenceChangeListener(changeListener)
            isChanged.set(true)
        }

        override fun hasChanged(): Boolean = isChanged.get()

        override fun reload(): Boolean {
            return isChanged.getAndSet(false)
        }

        override fun getAll(): Map<String, *> = prefs.all
        override fun getString(key: String?, defValue: String?): String? =
            prefs.getString(key, defValue)

        override fun getStringSet(
            key: String?,
            defValues: MutableSet<String>?
        ): MutableSet<String>? = prefs.getStringSet(key, defValues)

        override fun getInt(key: String?, defValue: Int): Int = prefs.getInt(key, defValue)
        override fun getLong(key: String?, defValue: Long): Long = prefs.getLong(key, defValue)
        override fun getFloat(key: String?, defValue: Float): Float = prefs.getFloat(key, defValue)
        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            prefs.getBoolean(key, defValue)

        override fun contains(key: String?): Boolean = prefs.contains(key)
        override fun edit(): SharedPreferences.Editor = prefs.edit()

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) {
            prefs.registerOnSharedPreferenceChangeListener(listener)
        }

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    /**
     * 远程偏好在启动极早期不可用时的只读空占位实现，防止单例初始化崩溃。
     */
    internal object EmptySharedPreferences : SharedPreferences {
        private val noOpEditor = object : SharedPreferences.Editor {
            override fun putString(key: String?, value: String?) = this
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = this
            override fun putLong(key: String?, value: Long) = this
            override fun putFloat(key: String?, value: Float) = this
            override fun putBoolean(key: String?, value: Boolean) = this
            override fun remove(key: String?) = this
            override fun clear() = this
            override fun commit(): Boolean = false
            override fun apply() = Unit
        }

        override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any>()
        override fun getString(key: String?, defValue: String?): String? = defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = defValue
        override fun getLong(key: String?, defValue: Long): Long = defValue
        override fun getFloat(key: String?, defValue: Float): Float = defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
        override fun contains(key: String?): Boolean = false
        override fun edit(): SharedPreferences.Editor = noOpEditor
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    /**
     * 确保偏好为最新状态，有变更时自动重新加载
     *
     * @receiver 待检查的 StateSharedPreferences 实例
     * @return 已同步到最新状态的同一实例
     */
    private fun StateSharedPreferences.ensureLatest(): StateSharedPreferences {
        if (hasChanged()) reload()
        return this
    }
}
