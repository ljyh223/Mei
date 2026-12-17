package com.ljyh.mei.playback.source

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import com.ljyh.mei.playback.source.SourceEntry.LxGroup
import com.ljyh.mei.playback.source.SourceEntry.NetEase
import com.ljyh.mei.playback.source.SourceEntry.Unblock
import com.ljyh.mei.utils.preferences.AudioSourceMode
import com.ljyh.mei.utils.preferences.AudioSourceModeKey
import org.junit.Assert.*
import org.junit.Test

class SourcePriorityConfigTest {
    @Test fun unconfiguredUsersKeepTheOfficialSourceFirst() {
        val priority = emptyPreferences().sourcePriority()
        assertEquals(listOf(NetEase, LxGroup, Unblock), priority.order)
        assertEquals(listOf(NetEase, LxGroup), priority.chain)
    }

    @Test fun legacyModesMapOntoEquivalentChains() {
        assertEquals(listOf(NetEase), legacy(AudioSourceMode.Off).chain)
        assertEquals(listOf(NetEase, LxGroup), legacy(AudioSourceMode.Lx).chain)
        assertEquals(listOf(NetEase, Unblock), legacy(AudioSourceMode.Unblock).chain)
    }

    @Test fun storedOrderDrivesExecutionAndMissingNodesAreAppended() {
        val priority = preferencesOf(
            SourcePriorityOrderKey to "LxGroup,NetEase",
            SourcePriorityEnabledKey to "LxGroup,NetEase",
        ).sourcePriority()
        assertEquals(listOf(LxGroup, NetEase, Unblock), priority.order)
        assertEquals(listOf(LxGroup, NetEase), priority.chain)
    }

    @Test fun unknownNamesAreIgnored() {
        val priority = preferencesOf(
            SourcePriorityOrderKey to "LxScript-x,LxGroup,NetEase",
            SourcePriorityEnabledKey to "LxScript-x,LxGroup",
        ).sourcePriority()
        assertEquals(listOf(LxGroup, NetEase, Unblock), priority.order)
        // The official source is never dropped, even if the stored set lost it.
        assertEquals(setOf(NetEase, LxGroup), priority.enabled)
    }

    @Test fun storedChainRoundTrips() {
        val priority = SourcePriority(listOf(Unblock, NetEase, LxGroup), setOf(Unblock, NetEase))
        val stored = preferencesOf(
            SourcePriorityOrderKey to priority.order.encodeSourceEntries(),
            SourcePriorityEnabledKey to priority.enabled.encodeSourceEntries(),
        ).sourcePriority()
        assertEquals(priority.order, stored.order)
        assertEquals(priority.enabled, stored.enabled)
        assertEquals(listOf(Unblock, NetEase), stored.chain)
    }

    @Test fun rowsMoveAndNodesSwitchWithoutDroppingTheOfficialSource() {
        val priority = SourcePriority()
        assertEquals(listOf(LxGroup, NetEase, Unblock), priority.withMove(1, -1).order)
        assertEquals(priority, priority.withMove(0, -1))
        assertEquals(priority, priority.withMove(2, 1))
        assertEquals(priority, priority.withEnabled(NetEase, false))
        assertEquals(listOf(NetEase), priority.withEnabled(LxGroup, false).chain)
        assertEquals(listOf(NetEase, LxGroup, Unblock), priority.withEnabled(Unblock, true).chain)
    }

    @Test fun reorderingInvalidatesTheChainSignature() {
        val default = SourcePriority()
        assertNotEquals(default.chain, default.withMove(1, -1).chain)
    }

    private fun legacy(mode: AudioSourceMode): SourcePriority =
        preferencesOf(AudioSourceModeKey to mode.name).sourcePriority()
}
