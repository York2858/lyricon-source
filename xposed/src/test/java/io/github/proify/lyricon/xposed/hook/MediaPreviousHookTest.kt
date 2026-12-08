/*
 * Copyright 2026 Proify, Tomakino
 * Licensed under the Apache License, Version 2.0
 * http://www.apache.org/licenses/LICENSE-2.0
 */

package io.github.proify.lyricon.xposed.hook

import android.view.KeyEvent
import io.github.proify.lyricon.xposed.hook.MediaPreviousHook.KeyDecision
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaPreviousHookTest {

    @Test
    fun `disabled flag passes all previous key events through`() {
        assertEquals(
            KeyDecision.PASS_THROUGH,
            MediaPreviousHook.decidePreviousKeyAction(
                keyCode = KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                action = KeyEvent.ACTION_DOWN,
                repeatCount = 0,
                enabled = false,
            ),
        )
    }

    @Test
    fun `enabled flag triggers once on initial previous action down and consumes action up`() {
        assertEquals(
            KeyDecision.TRIGGER_AND_CONSUME,
            MediaPreviousHook.decidePreviousKeyAction(
                keyCode = KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                action = KeyEvent.ACTION_DOWN,
                repeatCount = 0,
                enabled = true,
            ),
        )
        assertEquals(
            KeyDecision.CONSUME_ONLY,
            MediaPreviousHook.decidePreviousKeyAction(
                keyCode = KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                action = KeyEvent.ACTION_DOWN,
                repeatCount = 1,
                enabled = true,
            ),
        )
        assertEquals(
            KeyDecision.CONSUME_ONLY,
            MediaPreviousHook.decidePreviousKeyAction(
                keyCode = KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                action = KeyEvent.ACTION_UP,
                repeatCount = 0,
                enabled = true,
            ),
        )
    }

    @Test
    fun `other media keys always pass through`() {
        assertEquals(
            KeyDecision.PASS_THROUGH,
            MediaPreviousHook.decidePreviousKeyAction(
                keyCode = KeyEvent.KEYCODE_MEDIA_NEXT,
                action = KeyEvent.ACTION_DOWN,
                repeatCount = 0,
                enabled = true,
            ),
        )
        assertEquals(
            KeyDecision.PASS_THROUGH,
            MediaPreviousHook.decidePreviousKeyAction(
                keyCode = KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                action = KeyEvent.ACTION_DOWN,
                repeatCount = 0,
                enabled = true,
            ),
        )
    }
}
