package io.github.proify.lyricon.xposed.hook

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageHookerProcessTest {

    @Test
    fun matchesOnlyMainProcessName() {
        assertTrue(
            PackageHooker.isMainProcessName(
                currentProcessName = "com.android.systemui",
                packageName = "com.android.systemui"
            )
        )
    }

    @Test
    fun rejectsSecondaryProcessesAndBlankNames() {
        assertFalse(
            PackageHooker.isMainProcessName(
                currentProcessName = "com.android.systemui:screenshot",
                packageName = "com.android.systemui"
            )
        )
        assertFalse(
            PackageHooker.isMainProcessName(
                currentProcessName = "com.android.systemui:sysui_ext",
                packageName = "com.android.systemui"
            )
        )
        assertFalse(
            PackageHooker.isMainProcessName(
                currentProcessName = null,
                packageName = "com.android.systemui"
            )
        )
        assertFalse(
            PackageHooker.isMainProcessName(
                currentProcessName = "",
                packageName = "com.android.systemui"
            )
        )
    }
}
