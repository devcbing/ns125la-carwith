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
        assertFalse(flags.keepsPictureWhilePhoneSleeps())
    }

    @Test
    fun keepsPictureWhilePhoneSleeps_requiresAlwaysUnlockedWhenStuckInGroup0() {
        val onePlusDump = """
              DisplayDeviceInfo{"NS125LA-CastDisplay": uniqueId="virtual:com.android.shell,2000,NS125LA-CastDisplay,11", 1696 x 1072, state ON, FLAG_PRIVATE, FLAG_NEVER_BLANK, FLAG_PRESENTATION, FLAG_TRUSTED}
                mDisplayId=14
                mBaseDisplayInfo=DisplayInfo{"NS125LA-CastDisplay", displayId 14, displayGroupId 0, FLAG_PRIVATE, FLAG_NEVER_BLANK, state ON}
                mDisplayGroupId=0
        """.trimIndent()

        val flags = VirtualDisplayManager.parseActualDisplayFlags(14, onePlusDump)!!
        assertEquals(0, flags.groupId)
        assertTrue(flags.hasNeverBlank)
        assertFalse(flags.hasAlwaysUnlocked)
        assertTrue(flags.isScreenOffSafe)
        assertTrue(flags.blanksWhenPhoneSleeps())
        assertFalse(flags.keepsPictureWhilePhoneSleeps())
    }

    @Test
    fun keepsPictureWhilePhoneSleeps_acceptsNeverBlankPlusAlwaysUnlockedInGroup0() {
        val fixedDump = """
              DisplayDeviceInfo{"NS125LA-CastDisplay": uniqueId="virtual:com.android.shell,2000,NS125LA-CastDisplay,11", 1696 x 1072, state ON, FLAG_PRIVATE, FLAG_NEVER_BLANK, FLAG_ALWAYS_UNLOCKED, FLAG_TRUSTED}
                mDisplayId=14
                mBaseDisplayInfo=DisplayInfo{"NS125LA-CastDisplay", displayId 14, displayGroupId 0, FLAG_PRIVATE, FLAG_NEVER_BLANK, FLAG_ALWAYS_UNLOCKED, state ON}
                mDisplayGroupId=0
        """.trimIndent()

        val flags = VirtualDisplayManager.parseActualDisplayFlags(14, fixedDump)!!
        assertTrue(flags.keepsPictureWhilePhoneSleeps())
        assertFalse(flags.blanksWhenPhoneSleeps())
    }

    @Test
    fun parseCdmAssociationId_parsesPipeAndSpaceFormats() {
        val pipeOutput = """
            Max ID: 3
            Association ID | Package Name | Mac Address
            2 | com.example.other | 11:22:33:44:55:66
            3 | com.android.shell | 02:00:4E:53:12:5A
        """.trimIndent()
        assertEquals(
            3,
            VirtualDisplayManager.parseCdmAssociationId(pipeOutput, "com.android.shell", "02:00:4e:53:12:5a")
        )

        val spaceOutput = """
            7 com.android.shell 02:00:4e:53:12:5a
        """.trimIndent()
        assertEquals(
            7,
            VirtualDisplayManager.parseCdmAssociationId(spaceOutput, "com.android.shell", "02:00:4e:53:12:5a")
        )

        val selfManagedOutput = """
            Max ID: 5
            Association ID | Package Name | Mac Address
            5 | com.android.shell | null
        """.trimIndent()
        assertEquals(
            5,
            VirtualDisplayManager.parseCdmAssociationId(selfManagedOutput, "com.android.shell", "02:00:4e:53:12:5a")
        )

        val emptyOutput = """
            Max ID: 0
            Association ID | Package Name | Mac Address
        """.trimIndent()
        assertNull(
            VirtualDisplayManager.parseCdmAssociationId(emptyOutput, "com.android.shell", "02:00:4e:53:12:5a")
        )
    }
}
