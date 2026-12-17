package com.ljyh.mei.playback.source

import com.ljyh.mei.playback.source.SourceEntry.LxGroup
import com.ljyh.mei.playback.source.SourceEntry.NetEase
import com.ljyh.mei.playback.source.SourceEntry.Unblock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PrioritySourceResolverTest {

    // region speed first

    @Test fun speedFirstKeepsTheChainOrderWhenQualityIsEqual() = runBlocking {
        val lx = FakeProvider { candidate(LxGroup, QualityTier.High) }
        val netEase = FakeProvider { delay(40); candidate(NetEase, QualityTier.High) }
        val resolver = resolver(lxFirst, SourceStrategy.SpeedFirst, netEase = netEase, lx = lx)

        assertEquals(LxGroup, resolver.resolve(request(tier = QualityTier.Lossless))?.entry)
        // Both nodes race, so the slower one is asked even though it loses.
        assertEquals(1, netEase.calls)
    }

    @Test fun speedFirstUpgradesToABetterTierInsideTheWindow() = runBlocking {
        val lx = FakeProvider { candidate(LxGroup, QualityTier.High) }
        val netEase = FakeProvider { delay(60); candidate(NetEase, QualityTier.Lossless) }
        val resolver = resolver(lxFirst, SourceStrategy.SpeedFirst, netEase = netEase, lx = lx)

        assertEquals(NetEase, resolver.resolve(request(tier = QualityTier.Lossless))?.entry)
    }

    @Test fun speedFirstReturnsTargetWithoutWaitingForAnotherNode() = runBlocking {
        val resolver = resolver(
            lxFirst,
            SourceStrategy.SpeedFirst,
            netEase = FakeProvider { delay(5_000); null },
            lx = FakeProvider { candidate(LxGroup, QualityTier.High) },
        ).apply { timing = timing.copy(speedWindowMs = 4_000) }
        assertEquals(LxGroup, withTimeout(1_000) { resolver.resolve(request()) }?.entry)
    }

    @Test fun speedFirstReturnsLowerTierWhenAllNodesHaveAnswered() = runBlocking {
        val resolver = resolver(
            lxFirst,
            SourceStrategy.SpeedFirst,
            netEase = FakeProvider { null },
            lx = FakeProvider { candidate(LxGroup, QualityTier.Low) },
        ).apply { timing = timing.copy(speedWindowMs = 4_000) }
        assertEquals(QualityTier.Low, withTimeout(1_000) { resolver.resolve(request()) }?.tier)
    }

    @Test fun speedFirstKeepsTheFloorFromLosingToALowerTier() = runBlocking {
        val lx = FakeProvider { candidate(LxGroup, QualityTier.Low) }
        val netEase = FakeProvider { delay(40); candidate(NetEase, QualityTier.High) }
        val resolver = resolver(
            lxFirst.copy(minTier = QualityTier.High),
            SourceStrategy.SpeedFirst,
            netEase = netEase,
            lx = lx,
        )

        assertEquals(NetEase, resolver.resolve(request())?.entry)
    }

    @Test fun speedFirstStillPlaysBelowTheFloorWhenNothingReachesIt() = runBlocking {
        val lx = FakeProvider { candidate(LxGroup, QualityTier.Low) }
        val netEase = FakeProvider { candidate(NetEase, QualityTier.Low) }
        val resolver = resolver(
            lxFirst.copy(minTier = QualityTier.Lossless),
            SourceStrategy.SpeedFirst,
            netEase = netEase,
            lx = lx,
        )

        assertNotNull(resolver.resolve(request()))
    }

    @Test fun aFailingNodeDoesNotStopTheChain() = runBlocking {
        val lx = FakeProvider { throw IOException("no audio") }
        val netEase = FakeProvider { candidate(NetEase, QualityTier.High) }
        val resolver = resolver(lxFirst, SourceStrategy.SpeedFirst, netEase = netEase, lx = lx)

        assertEquals(NetEase, resolver.resolve(request())?.entry)
    }

    @Test fun cancellationIsNeverSwallowed() = runBlocking {
        val lx = FakeProvider { throw CancellationException("stopped") }
        val resolver = resolver(lxFirst, SourceStrategy.SpeedFirst, netEase = FakeProvider { null }, lx = lx)

        val thrown = runCatching { resolver.resolve(request()) }.exceptionOrNull()
        assertTrue(thrown is CancellationException)
    }

    @Test fun skippedNodesAreNotAsked() = runBlocking {
        val netEase = FakeProvider { candidate(NetEase, QualityTier.High) }
        val lx = FakeProvider { candidate(LxGroup, QualityTier.High) }
        val resolver = resolver(lxFirst, SourceStrategy.SpeedFirst, netEase = netEase, lx = lx)

        assertEquals(LxGroup, resolver.resolve(request(skip = setOf(NetEase)))?.entry)
        assertEquals(0, netEase.calls)
    }

    @Test fun disabledNodesStayOutOfTheChain() = runBlocking {
        val lx = FakeProvider { candidate(LxGroup, QualityTier.High) }
        val resolver = resolver(
            SourcePriority(DEFAULT_ORDER, setOf(NetEase)),
            SourceStrategy.SpeedFirst,
            netEase = FakeProvider { candidate(NetEase, QualityTier.High) },
            lx = lx,
        )

        assertEquals(NetEase, resolver.resolve(request())?.entry)
        assertEquals(0, lx.calls)
    }

    @Test fun anExhaustedChainReturnsNull() = runBlocking {
        val resolver = resolver(
            lxFirst,
            SourceStrategy.SpeedFirst,
            netEase = FakeProvider { null },
            lx = FakeProvider { null },
            unblock = FakeProvider { null },
        )
        assertNull(resolver.resolve(request()))
    }

    // endregion

    // region quality first

    @Test fun qualityFirstAsksTheTargetTierBeforeDropping() = runBlocking {
        val seen = mutableListOf<List<QualityTier>>()
        val lx = FakeProvider { request ->
            seen += request.tiers
            if (QualityTier.Lossless in request.tiers) null
            else candidate(LxGroup, QualityTier.High)
        }
        val resolver = resolver(
            lxFirst,
            SourceStrategy.QualityFirst,
            netEase = FakeProvider { null },
            lx = lx,
        )

        resolver.timing = resolver.timing.copy(targetBudgetMs = 8_000)
        val result = withTimeout(1_000) { resolver.resolve(request(tier = QualityTier.Lossless)) }
        assertEquals(QualityTier.High, result?.tier)
        assertEquals(listOf(listOf(QualityTier.Lossless)), seen.take(1))
        assertEquals(listOf(listOf(QualityTier.High)), seen.take(2).drop(1))
    }

    @Test fun qualityFirstStopsAtTheTierThatAnswers() = runBlocking {
        val seen = mutableListOf<QualityTier>()
        val lx = FakeProvider { request ->
            seen += request.tier
            candidate(LxGroup, request.tier)
        }
        val resolver = resolver(lxFirst, SourceStrategy.QualityFirst, netEase = FakeProvider { null }, lx = lx)

        val result = resolver.resolve(request(tier = QualityTier.Lossless))
        assertEquals(QualityTier.Lossless, result?.tier)
        assertEquals(listOf(QualityTier.Lossless), seen)
    }

    @Test fun qualityFirstReturnsNullWhenEveryTierFails() = runBlocking {
        val resolver = resolver(
            lxFirst,
            SourceStrategy.QualityFirst,
            netEase = FakeProvider { null },
            lx = FakeProvider { null },
        )
        assertNull(resolver.resolve(request(tier = QualityTier.High)))
    }

    @Test fun qualityFirstIgnoresNodesThatCannotStateTheirTier() = runBlocking {
        // Unblocking cannot declare a tier, so above the bottom step it is not eligible.
        val unblock = FakeProvider { candidate(Unblock, null) }
        val resolver = resolver(
            SourcePriority(DEFAULT_ORDER, setOf(NetEase, LxGroup, Unblock)),
            SourceStrategy.QualityFirst,
            netEase = FakeProvider { null },
            lx = FakeProvider { null },
            unblock = unblock,
        )

        val highFloor = request(tier = QualityTier.Lossless).copy(
            acceptedTiers = listOf(QualityTier.Lossless, QualityTier.High),
        )
        assertNull(resolver.resolve(highFloor))
        assertNotNull(resolver.resolve(request(tier = QualityTier.Low)))
    }

    @Test fun aRequestCanForceQualityFirstRegardlessOfTheSetting() = runBlocking {
        // Lossless playback and downloads must wait for the step even when speed-first is configured.
        val lx = FakeProvider { candidate(LxGroup, QualityTier.Lossless) }
        val resolver = resolver(lxFirst, SourceStrategy.SpeedFirst, netEase = FakeProvider { null }, lx = lx)

        val forced = request(tier = QualityTier.Lossless).copy(
            strategy = SourceStrategy.QualityFirst,
        )
        assertEquals(QualityTier.Lossless, resolver.resolve(forced)?.tier)
    }

    // endregion

    private val defaultPriority = SourcePriority(DEFAULT_ORDER, setOf(NetEase, LxGroup))
    private val lxFirst = defaultPriority.withMove(1, -1)

    private fun resolver(
        priority: SourcePriority,
        strategy: SourceStrategy,
        netEase: SourceProvider? = null,
        lx: SourceProvider? = null,
        unblock: SourceProvider? = null,
    ) = PrioritySourceResolver(
        buildMap {
            netEase?.let { put(NetEase, it) }
            lx?.let { put(LxGroup, it) }
            unblock?.let { put(Unblock, it) }
        },
        FakeConfig(priority.copy(strategy = strategy)),
    ).apply {
        timing = PrioritySourceResolver.Timing(
            staggerMs = 5,
            speedWindowMs = 200,
            targetBudgetMs = 80,
            lowerBudgetMs = 80,
            totalBudgetMs = 400,
        )
    }

    private fun request(
        skip: Set<SourceEntry> = emptySet(),
        tier: QualityTier = QualityTier.High,
    ) = SourceRequest(
        mediaId = "1",
        requestedQuality = tier.neteaseLevel,
        excluded = emptySet(),
        target = { null },
        skip = skip,
        tier = tier,
        acceptedTiers = QualityTier.descendingTo(tier),
    )

    private fun candidate(entry: SourceEntry, tier: QualityTier?) = SourceCandidate(
        url = "https://example.test/${entry.name}",
        identity = entry.name.lowercase(),
        cacheKeySuffix = "|${entry.name.lowercase()}",
        source = PlaybackSourceInfo(entry.label, tier?.label, declaredTier = tier),
        ttlMs = 60_000,
        entry = entry,
        tier = tier,
    )

    private class FakeConfig(private val value: SourcePriority) : SourcePriorityConfigSource {
        override suspend fun priority(): SourcePriority = value
    }

    private class FakeProvider(private val answer: suspend (SourceRequest) -> SourceCandidate?) : SourceProvider {
        var calls = 0
            private set

        override suspend fun resolve(request: SourceRequest): SourceCandidate? {
            calls++
            return answer(request)
        }
    }
}
