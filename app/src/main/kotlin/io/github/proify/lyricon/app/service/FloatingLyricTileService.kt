/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.app.service

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.edit
import io.github.proify.lyricon.app.LyriconApp
import io.github.proify.lyricon.app.util.LyricPrefs
import io.github.proify.lyricon.lyric.style.BasicStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 「悬浮窗歌词」快捷设置磁贴。
 *
 * 读取/写入悬浮窗基础样式偏好中的手动开关，并同步磁贴状态。
 * 词幕进程冷启动或重启后等待 XposedService 就绪再读写远程偏好，避免读写到本地空偏好导致状态错乱。
 */
class FloatingLyricTileService : TileService() {

    private val key = BasicStyle.KEY_FLOATING_MODE
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onStartListening() {
        super.onStartListening()
        serviceScope.launch {
            if (LyriconApp.awaitXposedService(3_000L) == null) return@launch
            syncTileState()
        }
    }

    override fun onClick() {
        super.onClick()
        serviceScope.launch {
            if (LyriconApp.awaitXposedService(3_000L) == null) return@launch
            val prefs = LyricPrefs.floatingBasicStylePrefs
            val enabled = !prefs.getBoolean(key, false)
            prefs.edit(commit = true) {
                putBoolean(key, enabled)
            }
            LyricPrefs.notifyLyricModeChanged(floatingMode = enabled)
            syncTileState(enabled)
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun syncTileState(forceEnabled: Boolean? = null) {
        val tile = qsTile ?: return
        val prefs = LyricPrefs.floatingBasicStylePrefs
        val enabled = forceEnabled ?: prefs.getBoolean(key, false)
        tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }
}
