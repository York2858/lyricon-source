/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.app.activity.lyric

import android.content.Intent
import android.os.Bundle
import io.github.proify.lyricon.app.activity.BaseActivity
import io.github.proify.lyricon.app.receiver.LyricGestureReceiver

/**
 * 无界面 Activity，用于通过隐式/显式 Intent 手动切换「悬浮窗歌词」或「歌词总开关」。
 *
 * 使用 `Theme.NoDisplay`，必须在 `onCreate` 同步 `finish()`；
 * 因此将实际切换转发给 [LyricGestureReceiver]，由其通过 `goAsync()` 等待 `XposedService` 就绪后执行。
 */
class ToggleFloatingLyricActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent?.action?.let { action ->
            sendBroadcast(
                Intent(action)
                    .setClass(this, LyricGestureReceiver::class.java)
                    .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            )
        }
        finish()
    }
}
