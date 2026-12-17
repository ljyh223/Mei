package com.ljyh.mei.playback.source.lx

import org.junit.Assert.*
import org.junit.Test

class SourceRecoveryPolicyTest {
    @Test fun officialUrlIsRefreshedOnceThenSkipped() {
        val policy = SourceRecoveryPolicy()
        assertTrue(policy.failed("1", "netease", neteaseTriedFirst = false))
        assertFalse(policy.snapshot("1").skipNetease)
        assertTrue(policy.failed("1", "netease", neteaseTriedFirst = false))
        assertTrue(policy.snapshot("1").skipNetease)
    }
    @Test fun badScriptResultIsExcludedWithoutAffectingAnotherSong() {
        val policy = SourceRecoveryPolicy()
        val bad = LxAudio("https://example.com/bad", "script1", "wy", "1", "320k")
        policy.failed("1", bad.identity, neteaseTriedFirst = true)
        assertTrue(policy.snapshot("1").skipNetease)
        assertEquals(setOf(bad.identity), policy.snapshot("1").excluded)
        assertTrue(policy.snapshot("2").excluded.isEmpty())
        assertFalse(policy.snapshot("2").skipNetease)
    }
    @Test fun aNodeAheadOfNeteaseDoesNotSilenceTheOfficialSource() {
        // With an LX-first chain the official URL was never asked, so it must stay eligible.
        val policy = SourceRecoveryPolicy()
        val bad = LxAudio("https://example.com/bad", "script1", "wy", "1", "320k")
        policy.failed("1", bad.identity, neteaseTriedFirst = false)
        assertFalse(policy.snapshot("1").skipNetease)
        assertEquals(setOf(bad.identity), policy.snapshot("1").excluded)
    }
    @Test fun readyErrorCyclesCannotRetryForever() {
        val policy = SourceRecoveryPolicy()
        repeat(6) { assertTrue(policy.failed("1", "source$it", neteaseTriedFirst = true)) }
        assertFalse(policy.failed("1", "source7", neteaseTriedFirst = true))
    }
    @Test fun temporaryFailuresExpire() {
        var now = 0L
        val policy = SourceRecoveryPolicy { now }
        policy.failed("1", "script|wy|1|320k", neteaseTriedFirst = true)
        now = 5 * 60_000
        assertTrue(policy.snapshot("1").excluded.isEmpty())
        assertFalse(policy.snapshot("1").skipNetease)
        assertTrue(policy.failed("1", "netease", neteaseTriedFirst = false))
    }
}
