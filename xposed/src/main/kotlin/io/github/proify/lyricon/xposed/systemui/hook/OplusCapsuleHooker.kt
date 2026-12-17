/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.systemui.hook

import android.graphics.Rect
import android.view.View
import androidx.core.view.allViews

object OplusCapsuleHooker {
    private const val SEEDLING_CAPSULE_CONTAINER =
        "com.oplus.systemui.plugins.seedling.capsule.ui.view.CapsuleContainer"

    private val mediaServiceIds = setOf("268451910", "268451911", "268452006")

    // Inspect this status bar only. Hidden and lock screen cards can retain active media keys.
    fun isShowing(statusBar: View): Boolean {
        if (!statusBar.isShown || statusBar.windowVisibility != View.VISIBLE) return false
        val bounds = Rect()
        return statusBar.rootView.allViews.any { view ->
            view.javaClass.simpleName == "CapsuleView" && view.isShown &&
                view.alpha > 0f && view.getGlobalVisibleRect(bounds) &&
                generateSequence(view.parent as? View) { it.parent as? View }
                    .takeWhile { it.alpha > 0f }
                    .any { it.javaClass.simpleName == "CapsuleContainer" && it.width > 0 && it.height > 0 }
        }
    }

    fun openMediaPanel(anchor: View) {
        for (container in anchor.rootView.allViews) {
            if (container.javaClass.name != SEEDLING_CAPSULE_CONTAINER) continue

            val viewModelField = container.javaClass.getDeclaredField("n").apply { isAccessible = true }
            val viewModel = viewModelField.get(container) ?: continue
            val viewModelType = viewModelField.type
            // ColorOS keeps card models in this cache even when the capsule view is hidden.
            val models = viewModelType.getDeclaredField("r").apply { isAccessible = true }
                .get(viewModel) as? Map<*, *> ?: continue
            val mediaKey = models.keys.filterIsInstance<String>().firstOrNull { key ->
                val parts = key.split('|')
                parts.getOrNull(1) == "com.android.systemui" &&
                    parts.getOrNull(2) in mediaServiceIds
            } ?: continue

            // Use the native expansion path, which selects the card by key and opens it.
            viewModelType.getMethod("w", String::class.java).invoke(viewModel, mediaKey)
            return
        }
    }
}
