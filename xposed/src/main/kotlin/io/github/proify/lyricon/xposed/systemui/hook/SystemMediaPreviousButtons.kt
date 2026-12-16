/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.systemui.hook

import android.app.KeyguardManager
import android.content.Context
import android.content.res.Resources
import android.view.View
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.proify.lyricon.app.bridge.AppBridge.LyricGesturePrefs.PreviousSource
import io.github.proify.lyricon.xposed.logger.YLog
import io.github.proify.lyricon.xposed.systemui.lyric.LyricPrefs

internal object SystemMediaPreviousButtons {
    private const val TAG = "SystemMediaPreviousButtons"

    fun install(module: XposedModule, context: Context, onPrevious: () -> Unit) {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        runCatching {
            module.hook(View::class.java.getDeclaredMethod("performClick"))
                .intercept(object : XposedInterface.Hooker {
                    override fun intercept(chain: XposedInterface.Chain): Any? {
                        val button = chain.thisObject as View
                        if (!button.isEnabled || !button.hasOnClickListeners()) return chain.proceed()
                        val source = sourceOf(button, keyguard?.isKeyguardLocked == true)
                        if (source == null || !LyricPrefs.replacesPrevious(source)) return chain.proceed()

                        YLog.info(TAG, "Replaced previous button in $source")
                        onPrevious()
                        return true
                    }
                })
        }.onFailure {
            YLog.error(TAG, "Failed to hook system media buttons", it)
        }
    }

    private fun sourceOf(button: View, locked: Boolean): PreviousSource? = when (button.resourceEntryName()) {
        "oplus_media_panel_action_pre" -> PreviousSource.CONTROL_CENTER
        "actionPrev", "cover_actionPrev" -> standardMediaSource(button, locked)
        "btn_prev" -> liveAlertSource(button, locked)
        else -> null
    }

    private fun standardMediaSource(button: View, locked: Boolean): PreviousSource? {
        for (parent in ancestors(button)) {
            when (parent.resourceEntryName()) {
                "quick_qs_panel", "quick_qs_panel_container", "qs_panel", "quick_settings_panel",
                "oplus_qs_tile_media_container" -> return PreviousSource.CONTROL_CENTER
                "notification_stack_scroller", "status_view_media_container", "cover_media_container" ->
                    return if (locked) PreviousSource.LOCKSCREEN else null
            }
        }
        return null
    }

    private fun liveAlertSource(button: View, locked: Boolean): PreviousSource? {
        for (parent in ancestors(button)) {
            when (parent.javaClass.name) {
                "com.oplus.systemui.plugins.seedling.card.ui.view.CardContainer",
                "com.oplus.systemui.plugins.seedling.card.ui.view.InstantContainer" ->
                    return PreviousSource.LIVE_ALERT
                "com.oplus.systemui.notification.lockscreen.capsule.NotificationCapsuleContainer",
                "com.android.systemui.statusbar.notification.stack.NotificationStackScrollLayout" ->
                    return if (locked) PreviousSource.LOCKSCREEN_LIVE_ALERT else null
            }
        }
        return null
    }

    private fun ancestors(view: View): Sequence<View> =
        generateSequence(view.parent as? View) { it.parent as? View }

    private fun View.resourceEntryName(): String? {
        if (id == View.NO_ID) return null
        return try {
            resources.getResourceEntryName(id)
        } catch (_: Resources.NotFoundException) {
            null
        }
    }
}
