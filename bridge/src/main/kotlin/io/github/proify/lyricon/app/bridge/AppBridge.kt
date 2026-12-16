/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.app.bridge

import androidx.annotation.Keep
import io.github.proify.lyricon.common.Constants

object AppBridge {

    @Keep
    fun isActive(): Boolean = false

    object MusicTagPrefs {
        // Stored in LyricStylePrefs.PREF_NAME_BASE, shared with SystemUI.
        const val KEY_DEFAULT_COMPONENT = "music_tags_default_component"
    }

    object LyricStylePrefs {
        const val LYRIC_STYLE_PREF_NAME_PREIFY: String = "lyricon_style_"

        const val DEFAULT_PACKAGE_NAME: String = Constants.APP_PACKAGE_NAME

        const val PREF_NAME_BASE: String = LYRIC_STYLE_PREF_NAME_PREIFY + "base"
        const val PREF_NAME_PACKAGE_MANAGER: String =
            LYRIC_STYLE_PREF_NAME_PREIFY + "package_manager"

        /** 悬浮窗基础样式偏好文件 */
        const val PREF_NAME_FLOATING_BASE_STYLE: String = "floatingBaseLyricStyle"

        /** 悬浮窗包级样式偏好文件 */
        const val PREF_NAME_FLOATING_PACKAGE_STYLE: String = "floatingPackageStyle"
        const val KEY_ENABLED_PACKAGES: String = "enables"
        const val KEY_CONFIGURED_PACKAGES: String = "configured"

        fun getPackageStylePrefName(packageName: String): String {
            val prefix = LYRIC_STYLE_PREF_NAME_PREIFY + "app_"
            return prefix + (packageName.replace(".", "_"))
        }

    }

    /**
     * 状态栏歌词手势控制配置 (Status Bar Lyric Gesture Control)
     *
     * 存储于基础样式偏好 (lyricon_style_base) 中,App 端写入,Xposed 端读取。
     * 四种手势(左滑/右滑/单击/长按)均可独立配置动作。
     */
    object LyricGesturePrefs {

        /* ---------- 偏好键 ---------- */

        /** 是否启用手势控制 */
        const val KEY_ENABLED: String = "lyric_style_base_gesture_enable"

        /** 左滑 */
        const val KEY_SWIPE_LEFT: String = "lyric_style_base_gesture_swipe_left"

        /** 右滑 */
        const val KEY_SWIPE_RIGHT: String = "lyric_style_base_gesture_swipe_right"

        /** 单击 */
        const val KEY_TAP: String = "lyric_style_base_gesture_tap"

        /** 长按 */
        const val KEY_LONG_PRESS: String = "lyric_style_base_gesture_long_press"

        /** 是否启用震动反馈 */
        const val KEY_HAPTIC: String = "lyric_style_base_gesture_haptic"

        /* ---------- 动作定义 ---------- */

        /** 无动作 */
        const val ACTION_NONE: Int = 0

        /** 播放 / 暂停 */
        const val ACTION_TOGGLE_PLAY: Int = 1

        /** 上一曲 */
        const val ACTION_PREVIOUS: Int = 2

        /** 下一曲 */
        const val ACTION_NEXT: Int = 3

        /** 打开控制面板 */
        const val ACTION_OPEN_CONTROL: Int = 4

        const val ACTION_SWITCH_LYRIC_MODE: Int = 5
        const val ACTION_TOGGLE_LYRICS: Int = 6
        const val ACTION_OPEN_LYRICO_RECOGNITION: Int = 7
        const val ACTION_TOGGLE_FAVORITE: Int = 8
        const val ACTION_OPEN_SYSTEM_MEDIA: Int = 9

        /** 将手势与控制面板中的「上一首」替换为「喜爱 / 取消喜爱」 */
        const val KEY_REPLACE_PREVIOUS_WITH_FAVORITE: String =
            "lyric_style_base_replace_previous_with_favorite"

        /** 点击喜爱 / 取消喜爱时通过报幕语音播报 */
        const val KEY_LOCKSCREEN_FAVORITE_ENABLED = "lyric_style_base_lockscreen_favorite_enabled"
        const val DEFAULT_LOCKSCREEN_FAVORITE_ENABLED = false

        const val KEY_FAVORITE_VOICE_ANNOUNCE: String =
            "lyric_style_base_favorite_voice_announce"

        /** 喜爱成功时的语音播报文字 */
        const val KEY_FAVORITE_VOICE_ADDED_TEXT: String =
            "lyric_style_base_favorite_voice_added_text"

        /** 取消喜爱时的语音播报文字 */
        const val KEY_FAVORITE_VOICE_REMOVED_TEXT: String =
            "lyric_style_base_favorite_voice_removed_text"

        /** 喜爱语音播报音量（0..100） */
        const val KEY_FAVORITE_VOICE_VOLUME: String =
            "lyric_style_base_favorite_voice_volume"

        /* ---------- 默认值 ---------- */

        const val DEFAULT_ENABLED: Boolean = true
        const val DEFAULT_HAPTIC: Boolean = true
        const val DEFAULT_REPLACE_PREVIOUS_WITH_FAVORITE: Boolean = false

        enum class PreviousSource(suffix: String) {
            STATUS_BAR("status_bar"),
            LYRIC_PANEL("lyric_panel"),
            IMMERSIVE("immersive"),
            CONTROL_CENTER("control_center"),
            LOCKSCREEN("lockscreen"),
            LOCKSCREEN_LIVE_ALERT("lockscreen_live_alert"),
            LIVE_ALERT("live_alert"),
            BLUETOOTH("bluetooth"),
            ;

            val preferenceKey: String = "${KEY_REPLACE_PREVIOUS_WITH_FAVORITE}_$suffix"
        }

        fun previousFavoriteDefault(preferences: android.content.SharedPreferences): Boolean =
            preferences.getBoolean(KEY_REPLACE_PREVIOUS_WITH_FAVORITE, DEFAULT_REPLACE_PREVIOUS_WITH_FAVORITE)

        fun replacesPrevious(preferences: android.content.SharedPreferences, source: PreviousSource): Boolean =
            preferences.getBoolean(source.preferenceKey, previousFavoriteDefault(preferences))

        const val DEFAULT_FAVORITE_VOICE_ANNOUNCE: Boolean = true
        const val DEFAULT_FAVORITE_VOICE_ADDED_TEXT: String = "已收藏"
        const val DEFAULT_FAVORITE_VOICE_REMOVED_TEXT: String = "已取消收藏"
        const val DEFAULT_FAVORITE_VOICE_VOLUME: Int = 100
        const val DEFAULT_SWIPE_LEFT: Int = ACTION_NEXT
        const val DEFAULT_SWIPE_RIGHT: Int = ACTION_PREVIOUS
        const val DEFAULT_TAP: Int = ACTION_OPEN_CONTROL
        const val DEFAULT_LONG_PRESS: Int = ACTION_TOGGLE_PLAY
    }

}
