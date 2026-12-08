/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.bluetooth

import android.app.Application
import android.content.Intent
import android.content.SharedPreferences
import io.github.proify.lyricon.app.bridge.AppBridge
import io.github.proify.lyricon.common.PackageNames
import io.github.proify.lyricon.xposed.hook.MediaPreviousHook
import io.github.proify.lyricon.xposed.hook.PackageHooker
import io.github.proify.lyricon.xposed.logger.YLog

/**
 * 蓝牙进程 Hook 入口：拦截蓝牙耳机 AVRCP 发出的上一首媒体按键，
 * 在开启「上一首替换为喜爱」时通知 SystemUI 切换喜爱并播报。
 */
object BluetoothHooker : PackageHooker() {

    private const val TAG = "BluetoothHooker"

    @Volatile
    private var basePrefs: SharedPreferences? = null

    override fun onHook() {
        doOnAppCreated { application ->
            YLog.info(TAG, "BluetoothHooker initialized in ${application.packageName}")
            MediaPreviousHook.install(
                module = module,
                sourceTag = "Bluetooth",
                isEnabled = ::isReplacePreviousWithFavoriteEnabled,
                onPrevious = { dispatchToggleFavoriteBroadcast(application) },
            )
        }
    }

    private fun isReplacePreviousWithFavoriteEnabled(): Boolean {
        val prefs = basePrefs ?: runCatching {
            module.getRemotePreferences(AppBridge.LyricStylePrefs.PREF_NAME_BASE)
        }.onFailure {
            YLog.error(TAG, "Failed to read remote prefs from bluetooth", it)
        }.getOrNull()?.also { basePrefs = it }

        return prefs?.getBoolean(
            AppBridge.LyricGesturePrefs.KEY_REPLACE_PREVIOUS_WITH_FAVORITE,
            AppBridge.LyricGesturePrefs.DEFAULT_REPLACE_PREVIOUS_WITH_FAVORITE,
        ) == true
    }

    private fun dispatchToggleFavoriteBroadcast(application: Application) {
        runCatching {
            val intent = Intent(MediaPreviousHook.ACTION_TOGGLE_FAVORITE_MEDIA_KEY)
                .setPackage(PackageNames.SYSTEM_UI)
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            application.sendBroadcast(intent)
        }.onFailure {
            YLog.error(TAG, "Failed to notify SystemUI for favorite toggle", it)
        }
    }
}
