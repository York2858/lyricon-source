package io.github.proify.lyricon.xposed.systemui.util

import android.content.SharedPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashDetectorTest {

    private class MemoryPrefs : SharedPreferences {
        private val map = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = map.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val updates = linkedMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { updates[key!!] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { updates[key!!] = values }
            override fun putInt(key: String?, value: Int) = apply { updates[key!!] = value }
            override fun putLong(key: String?, value: Long) = apply { updates[key!!] = value }
            override fun putFloat(key: String?, value: Float) = apply { updates[key!!] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { updates[key!!] = value }
            override fun remove(key: String?) = apply { updates[key!!] = null }
            override fun clear() = apply { clearAll = true; updates.clear() }
            override fun commit(): Boolean {
                if (clearAll) map.clear()
                updates.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
                return true
            }
            override fun apply() {
                commit()
            }
        }
    }

    @Test
    fun threeStartsWithinWindowTriggerContinuousCrash() {
        var now = 1_000_000L
        val detector = CrashDetector(MemoryPrefs()) { now }

        detector.record()
        assertFalse(detector.isContinuousCrash())

        now += 5_000L
        detector.record()
        assertFalse(detector.isContinuousCrash())

        now += 5_000L
        detector.record()
        assertTrue(detector.isContinuousCrash())
    }

    @Test
    fun backwardClockJumpOnRebootDoesNotTriggerSafeMode() {
        var now = 1_750_000_000_000L
        val detector = CrashDetector(MemoryPrefs()) { now }

        detector.record()
        now += 2_000L
        detector.record()
        assertFalse(detector.isContinuousCrash())

        // Simulate reboot before RTC/NTP sync where wall clock starts earlier than previous boot.
        now = 946_684_800_000L
        detector.record()
        assertFalse(detector.isContinuousCrash())
    }

    @Test
    fun startsBeyondWindowResetCount() {
        var now = 1_000_000L
        val detector = CrashDetector(MemoryPrefs()) { now }

        detector.record()
        now += 1_000L
        detector.record()

        now += 25_000L
        detector.record()
        assertFalse(detector.isContinuousCrash())
    }

    @Test
    fun resetClearsCrashHistory() {
        var now = 1_000_000L
        val detector = CrashDetector(MemoryPrefs()) { now }

        repeat(3) {
            detector.record()
            now += 1_000L
        }
        assertTrue(detector.isContinuousCrash())

        detector.reset()
        assertFalse(detector.isContinuousCrash())
    }
}
