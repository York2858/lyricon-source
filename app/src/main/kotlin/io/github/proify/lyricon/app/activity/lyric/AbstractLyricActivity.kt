/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.app.activity.lyric

import android.os.Bundle
import io.github.libxposed.service.XposedService
import io.github.proify.lyricon.app.LyriconApp
import io.github.proify.lyricon.app.activity.BaseActivity
import java.util.concurrent.atomic.AtomicBoolean

abstract class AbstractLyricActivity : BaseActivity() {

    protected open val recreateWhenXposedServiceReady: Boolean = true

    private val waitingForXposedService = AtomicBoolean(false)

    private val xposedServiceListener = object : LyriconApp.XposedServiceStateListener {
        override fun onServiceStateChanged(service: XposedService?) {
            if (service != null && waitingForXposedService.compareAndSet(true, false)) {
                LyriconApp.removeXposedServiceStateListener(this)
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        onXposedServiceReady()
                    }
                }
            }
        }
    }

    protected open fun onXposedServiceReady() {
        recreate()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 进程被杀后系统直接恢复设置页时，XposedService 尚未完成异步绑定，
        // 绑定就绪后重建页面以切换到真实远程偏好，避免继续读写本地空偏好。
        if (recreateWhenXposedServiceReady && LyriconApp.xposedService == null) {
            waitingForXposedService.set(true)
            LyriconApp.addXposedServiceStateListener(xposedServiceListener, notifyImmediately = true)
        }
    }

    override fun onDestroy() {
        waitingForXposedService.set(false)
        LyriconApp.removeXposedServiceStateListener(xposedServiceListener)
        super.onDestroy()
    }
}