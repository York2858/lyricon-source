/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.hook

import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.view.KeyEvent
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.proify.lyricon.xposed.logger.YLog
import java.lang.reflect.Method

/**
 * 拦截系统媒体控制接口上的「上一首」触发（播放器控制卡片、蓝牙耳机等），
 * 在启用「上一首替换为喜爱」时改走喜爱切换与语音播报，而保留原图标外观。
 */
object MediaPreviousHook {

    private const val TAG = "MediaPreviousHook"

    const val ACTION_TOGGLE_FAVORITE_MEDIA_KEY: String =
        "io.github.proify.lyricon.xposed.ACTION_TOGGLE_FAVORITE_MEDIA_KEY"

    fun install(
        module: XposedModule,
        sourceTag: String,
        isEnabled: () -> Boolean,
        onPrevious: () -> Unit,
    ) {
        hookTransportControlsSkipPrevious(module, sourceTag, isEnabled, onPrevious)
        hookControllerDispatchMediaButton(module, sourceTag, isEnabled, onPrevious)
        hookMediaKeyDispatchMethods(
            module = module,
            clazz = MediaSessionManager::class.java,
            sourceTag = "$sourceTag/MediaSessionManager",
            isEnabled = isEnabled,
            onPrevious = onPrevious,
        )
        hookMediaKeyDispatchMethods(
            module = module,
            clazz = AudioManager::class.java,
            sourceTag = "$sourceTag/AudioManager",
            isEnabled = isEnabled,
            onPrevious = onPrevious,
        )
    }

    private fun hookTransportControlsSkipPrevious(
        module: XposedModule,
        sourceTag: String,
        isEnabled: () -> Boolean,
        onPrevious: () -> Unit,
    ) {
        runCatching {
            val method = MediaController.TransportControls::class.java.getDeclaredMethod("skipToPrevious")
            module.hook(method).intercept(object : XposedInterface.Hooker {
                override fun intercept(chain: XposedInterface.Chain): Any? {
                    if (isEnabled()) {
                        YLog.info(TAG, "[$sourceTag] Intercepted TransportControls.skipToPrevious")
                        onPrevious()
                        return null
                    }
                    return chain.proceed()
                }
            })
        }.onFailure {
            YLog.error(TAG, "[$sourceTag] Failed to hook TransportControls.skipToPrevious", it)
        }
    }

    private fun hookControllerDispatchMediaButton(
        module: XposedModule,
        sourceTag: String,
        isEnabled: () -> Boolean,
        onPrevious: () -> Unit,
    ) {
        runCatching {
            val method = MediaController::class.java.getDeclaredMethod(
                "dispatchMediaButtonEvent",
                KeyEvent::class.java,
            )
            hookKeyEventMethod(
                module = module,
                method = method,
                keyEventIndex = 0,
                sourceTag = "$sourceTag/MediaController",
                isEnabled = isEnabled,
                onPrevious = onPrevious,
            )
        }.onFailure {
            YLog.error(TAG, "[$sourceTag] Failed to hook MediaController.dispatchMediaButtonEvent", it)
        }
    }

    private fun hookMediaKeyDispatchMethods(
        module: XposedModule,
        clazz: Class<*>,
        sourceTag: String,
        isEnabled: () -> Boolean,
        onPrevious: () -> Unit,
    ) {
        runCatching {
            val methods = clazz.declaredMethods.filter { method ->
                method.name.startsWith("dispatchMediaKeyEvent") &&
                    method.parameterTypes.any { it == KeyEvent::class.java }
            }
            for (method in methods) {
                val keyEventIndex = method.parameterTypes.indexOfFirst { it == KeyEvent::class.java }
                if (keyEventIndex >= 0) {
                    hookKeyEventMethod(
                        module = module,
                        method = method,
                        keyEventIndex = keyEventIndex,
                        sourceTag = "$sourceTag.${method.name}",
                        isEnabled = isEnabled,
                        onPrevious = onPrevious,
                    )
                }
            }
        }.onFailure {
            YLog.error(TAG, "[$sourceTag] Failed to hook dispatchMediaKeyEvent methods", it)
        }
    }

    private fun hookKeyEventMethod(
        module: XposedModule,
        method: Method,
        keyEventIndex: Int,
        sourceTag: String,
        isEnabled: () -> Boolean,
        onPrevious: () -> Unit,
    ) {
        val returnsBoolean = method.returnType == Boolean::class.javaPrimitiveType
        module.hook(method).intercept(object : XposedInterface.Hooker {
            override fun intercept(chain: XposedInterface.Chain): Any? {
                val keyEvent = chain.args.getOrNull(keyEventIndex) as? KeyEvent
                if (handlePreviousKeyEvent(keyEvent, sourceTag, isEnabled, onPrevious)) {
                    return if (returnsBoolean) true else null
                }
                return chain.proceed()
            }
        })
    }

    internal enum class KeyDecision { PASS_THROUGH, TRIGGER_AND_CONSUME, CONSUME_ONLY }

    internal fun decidePreviousKeyAction(
        keyCode: Int,
        action: Int,
        repeatCount: Int,
        enabled: Boolean,
    ): KeyDecision {
        if (keyCode != KeyEvent.KEYCODE_MEDIA_PREVIOUS || !enabled) {
            return KeyDecision.PASS_THROUGH
        }
        return if (action == KeyEvent.ACTION_DOWN && repeatCount == 0) {
            KeyDecision.TRIGGER_AND_CONSUME
        } else {
            KeyDecision.CONSUME_ONLY
        }
    }

    private fun handlePreviousKeyEvent(
        keyEvent: KeyEvent?,
        sourceTag: String,
        isEnabled: () -> Boolean,
        onPrevious: () -> Unit,
    ): Boolean {
        if (keyEvent == null) return false
        return when (decidePreviousKeyAction(keyEvent.keyCode, keyEvent.action, keyEvent.repeatCount, isEnabled())) {
            KeyDecision.PASS_THROUGH -> false
            KeyDecision.TRIGGER_AND_CONSUME -> {
                YLog.info(TAG, "[$sourceTag] Intercepted KEYCODE_MEDIA_PREVIOUS ACTION_DOWN")
                onPrevious()
                true
            }
            KeyDecision.CONSUME_ONLY -> {
                YLog.debug(
                    TAG,
                    "[$sourceTag] Consumed KEYCODE_MEDIA_PREVIOUS action=${keyEvent.action} repeat=${keyEvent.repeatCount}",
                )
                true
            }
        }
    }
}
