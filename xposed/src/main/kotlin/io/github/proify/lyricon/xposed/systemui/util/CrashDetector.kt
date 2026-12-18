/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

@file:Suppress("unused")

package io.github.proify.lyricon.xposed.systemui.util

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.proify.lyricon.common.util.safe

/**
 * 闪退检测工具类
 */
class CrashDetector internal constructor(
    private val prefs: SharedPreferences,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private constructor(context: Context) : this(openCrashPrefs(context))

    companion object {
        private const val PREFS_NAME = "crash_detector_prefs"
        private const val KEY_CRASH_COUNT = "crash_count"
        private const val KEY_FIRST_CRASH_TIME = "first_crash_time"

        private const val TIME_WINDOW_MS = 20 * 1000L
        private const val CRASH_THRESHOLD = 3

        @Volatile
        private var instance: CrashDetector? = null

        private fun openCrashPrefs(context: Context): SharedPreferences {
            val storageContext = runCatching {
                context.createDeviceProtectedStorageContext()
            }.getOrDefault(context)
            return runCatching {
                storageContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).safe()
            }.getOrElse {
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).safe()
            }
        }

        fun getInstance(context: Context): CrashDetector {
            return instance ?: synchronized(this) {
                instance ?: CrashDetector(context.applicationContext).also {
                    instance = it
                }
            }
        }
    }

    private val lock = Any()

    /**
     * 记录一次潜在的崩溃事件
     */
    fun record() {
        synchronized(lock) {
            val now = clock()
            val currentCount = prefs.getInt(KEY_CRASH_COUNT, 0)
            val firstCrashTime = prefs.getLong(KEY_FIRST_CRASH_TIME, 0L)

            // 判断是否超出时间窗口（时钟回拨时同样重置窗口，避免重启前 RTC 同步误判连续崩溃）
            val elapsed = now - firstCrashTime
            val isOutOfWindow = elapsed < 0L || elapsed > TIME_WINDOW_MS

            val newCount: Int
            val newFirstCrashTime: Long

            if (isOutOfWindow || currentCount == 0) {
                // 重置计数,开始新的时间窗口
                newCount = 1
                newFirstCrashTime = now
            } else {
                // 在时间窗口内,累加计数
                newCount = currentCount + 1
                newFirstCrashTime = firstCrashTime
            }

            prefs.edit(commit = true) {
                putInt(KEY_CRASH_COUNT, newCount)
                putLong(KEY_FIRST_CRASH_TIME, newFirstCrashTime)
            }
        }
    }

    /**
     * 检查是否发生连续崩溃
     */
    fun isContinuousCrash(): Boolean {
        synchronized(lock) {
            val now = clock()
            val count = prefs.getInt(KEY_CRASH_COUNT, 0)
            val firstCrashTime = prefs.getLong(KEY_FIRST_CRASH_TIME, 0L)

            // 检查是否在时间窗口内且达到阈值
            val elapsed = now - firstCrashTime
            val inWindow = elapsed in 0L..TIME_WINDOW_MS
            val reachedThreshold = count >= CRASH_THRESHOLD

            return inWindow && reachedThreshold
        }
    }

    /**
     * 重置所有崩溃记录
     */
    fun reset() {
        synchronized(lock) {
            prefs.edit(commit = true) {
                clear()
            }
        }
    }
}