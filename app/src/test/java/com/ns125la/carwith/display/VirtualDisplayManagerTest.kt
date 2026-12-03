package com.ns125la.carwith.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VirtualDisplayManagerTest {

    @Test
    fun parseActualDisplayFlags_detectsHonorGroup0WithoutNeverBlankAsUnsafe() {
        val honorDump = """
              DisplayDeviceInfo{"NS125LA-CastDisplay": uniqueId="virtual:com.android.shell,2000,NS125LA-CastDisplay,56", 1696 x 1072, state ON, FLAG_PRIVATE, FLAG_PRESENTATION, FLAG_OWN_CONTENT_ONLY, FLAG_DESTROY_CONTENT_ON_REMOVAL, FLAG_TRUSTED, FLAG_OWN_DISPLAY_GROUP, FLAG_ALWAYS_UNLOCKED}
                mDisplayId=0
                mDisplayGroupId=0
                mDisplayId=58
                mBaseDisplayInfo=DisplayInfo{"NS125LA-CastDisplay", displayId 58, displayGroupId 0, FLAG_PRIVATE, FLAG_PRESENTATION, FLAG_TRUSTED, FLAG_OWN_DISPLAY_GROUP, FLAG_ALWAYS_UNLOCKED, state ON}
                mDisplayGroupId=0
        """.trimIndent()

        val flags = VirtualDisplayManager.parseActualDisplayFlags(58, honorDump)!!
        assertEquals(0, flags.groupId)
        assertEquals("ON", flags.state)
        assertFalse(flags.hasNeverBlank)
        assertTrue(flags.hasPrivate)
        assertTrue(flags.hasOwnGroup)
        assertTrue(flags.hasAlwaysUnlocked)
        assertTrue(flags.hasTrusted)
        assertFalse(flags.isScreenOffSafe)
    }

    @Test
    fun parseActualDisplayFlags_acceptsGroup0WhenNeverBlankIsPresent() {
        val neverBlankDump = """
              DisplayDeviceInfo{"NS125LA-CastDisplay": uniqueId="virtual:com.android.shell,2000,NS125LA-CastDisplay,1", 1600 x 960, state ON, FLAG_PRIVATE, FLAG_NEVER_BLANK, FLAG_PRESENTATION, FLAG_TRUSTED, FLAG_ALWAYS_UNLOCKED}
                mDisplayId=0
                mDisplayGroupId=0
                mDisplayId=12
                mBaseDisplayInfo=DisplayInfo{"NS125LA-CastDisplay", displayId 12, displayGroupId 0, FLAG_PRIVATE, FLAG_NEVER_BLANK, state ON}
        """.trimIndent()

        val flags = VirtualDisplayManager.parseActualDisplayFlags(12, neverBlankDump)!!
        assertEquals(0, flags.groupId)
        assertTrue(flags.hasNeverBlank)
        assertTrue(flags.isScreenOffSafe)
    }

    @Test
    fun parseActualDisplayFlags_acceptsDedicatedDisplayGroupEvenWithoutNeverBlank() {
        val dedicatedGroupDump = """
              DisplayDeviceInfo{"NS125LA-CastDisplay": uniqueId="virtual:com.android.shell,2000,NS125LA-CastDisplay,2", 1600 x 960, state ON, FLAG_PRIVATE, FLAG_TRUSTED, FLAG_OWN_DISPLAY_GROUP, FLAG_ALWAYS_UNLOCKED}
                mDisplayId=0
                mDisplayGroupId=0
                mDisplayId=21
                mBaseDisplayInfo=DisplayInfo{"NS125LA-CastDisplay", displayId 21, displayGroupId 2, FLAG_PRIVATE, FLAG_TRUSTED, FLAG_OWN_DISPLAY_GROUP, FLAG_ALWAYS_UNLOCKED, state ON}
                mDisplayGroupId=2
        """.trimIndent()

        val flags = VirtualDisplayManager.parseActualDisplayFlags(21, dedicatedGroupDump)!!
        assertEquals(2, flags.groupId)
        assertFalse(flags.hasNeverBlank)
        assertTrue(flags.isScreenOffSafe)
    }

    @Test
    fun parseActualDisplayFlags_doesNotMisreadMainDisplayGroup0WhenVirtualDisplayGroupMissing() {
        val huaweiLegacyDump = """
              DisplayDeviceInfo{"NS125LA-CastDisplay": uniqueId="virtual:com.android.shell,2000,NS125LA-CastDisplay,2021", 960 x 1840, state ON, FLAG_PRIVATE, FLAG_NEVER_BLANK}
                mDisplayId=0
                mDisplayGroupId=0
        """.trimIndent()

        val flags = VirtualDisplayManager.parseActualDisplayFlags(2021, huaweiLegacyDump)!!
        assertNull(flags.groupId)
        assertTrue(flags.hasNeverBlank)
        assertTrue(flags.isScreenOffSafe)
    }
}
