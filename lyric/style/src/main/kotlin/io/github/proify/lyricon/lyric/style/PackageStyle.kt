/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.lyric.style

import android.content.SharedPreferences
import android.os.Parcelable
import io.github.proify.lyricon.common.util.safe
import kotlinx.parcelize.Parcelize
import kotlinx.serialization.Serializable

@Parcelize
@Serializable
data class PackageStyle(
    var logo: LogoStyle = LogoStyle(),
    var text: TextStyle = TextStyle(),
    var anim: AnimStyle = AnimStyle()
) : AbstractStyle(), Parcelable {

    fun loadFloating(preferences: SharedPreferences) {
        load(preferences)
        // Older builds automatically persisted false when rainbow was turned off.
        // Only a deliberate floating-window override should suppress the gradient.
        text.enableRainbowColorForSecondary = text.enableRainbowTextColor &&
            preferences.safe().getBoolean(TextStyle.KEY_FLOATING_SECONDARY_RAINBOW, true)
    }

    override fun onLoad(preferences: SharedPreferences) {
        logo.load(preferences)
        text.load(preferences)
        anim.load(preferences)
    }

    override fun onWrite(editor: SharedPreferences.Editor) {
        logo.write(editor)
        text.write(editor)
        anim.write(editor)
    }
}