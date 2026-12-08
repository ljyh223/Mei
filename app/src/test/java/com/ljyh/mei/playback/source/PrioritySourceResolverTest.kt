package com.ljyh.mei.playback.source

import com.ljyh.mei.playback.source.SourceEntry.LxGroup
import com.ljyh.mei.playback.source.SourceEntry.NetEase
import com.ljyh.mei.playback.source.SourceEntry.Unblock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class PrioritySourceResolverTest {

    @Test fun theFirstNodeThatProducesAStreamWins() = runBlocking {
        val lx = FakeProvider { candidate(LxGroup) }
        val netEase = FakeProvider { candidate(NetEase) }
        val resolver = resolver(lxFirst, netEase = netEase, lx = lx)

        assertEquals(LxGroup, resolver.resolve(request())?.entry)
        assertEquals(1, lx.calls)
        assertEquals(0, netEase.calls)
    }

    @Test fun anEmptyNodeFallsThroughToTheNextOne() = runBlocking {
        val lx = FakeProvider { null }
        val netEase = FakeProvider { candidate(NetEase) }
        val resolver = resolver(lxFirst, netEase = netEase, lx = lx)

        assertEquals(NetEase, resolver.resolve(request())?.entry)
        assertEquals(1, lx.calls)
        assertEquals(1, netEase.calls)
    }

    @Test fun aFailingNodeDoesNotStopTheChain() = runBlocking {
        val lx = FakeProvider { throw IOException("no audio") }
        val netEase = FakeProvider { candidate(NetEase) }
        val resolver = resolver(lxFirst, netEase = netEase, lx = lx)

        assertEquals(NetEase, resolver.resolve(request())?.entry)
    }

    @Test fun cancellationIsNeverSwallowed() = runBlocking {
        val cancelled = CancellationException("stopped")
        val lx = FakeProvider { throw cancelled }
        val netEase = FakeProvider { candidate(NetEase) }
        val resolver = resolver(lxFirst, netEase = netEase, lx = lx)

        val thrown = runCatching { resolver.resolve(request()) }.exceptionOrNull()
        assertSame(cancelled, thrown)
        assertEquals(0, netEase.calls)
    }

    @Test fun skippedNodesAreNotAsked() = runBlocking {
        val lx = FakeProvider { candidate(LxGroup) }
        val netEase = FakeProvider { candidate(NetEase) }
        val resolver = resolver(lxFirst, netEase = netEase, lx = lx)

        assertEquals(LxGroup, resolver.resolve(request(skip = setOf(NetEase)))?.entry)
        assertEquals(1, lx.calls)
        assertEquals(0, netEase.calls)
    }

    @Test fun disabledNodesStayOutOfTheChain() = runBlocking {
        val lx = FakeProvider { candidate(LxGroup) }
        val netEase = FakeProvider { candidate(NetEase) }
        val resolver = resolver(defaultPriority, netEase = netEase, lx = lx)

        assertEquals(NetEase, resolver.resolve(request())?.entry)
        assertEquals(0, lx.calls)
    }

    @Test fun anExhaustedChainReturnsNull() = runBlocking {
        val resolver = resolver(
            lxFirst,
            netEase = FakeProvider { null },
            lx = FakeProvider { null },
            unblock = FakeProvider { null },
        )
        assertNull(resolver.resolve(request()))
    }

    private val defaultPriority = SourcePriority(DEFAULT_ORDER, setOf(NetEase, LxGroup))
    private val lxFirst = SourcePriority(DEFAULT_ORDER, setOf(NetEase, LxGroup))
        .withMove(1, -1)

    private fun resolver(
        priority: SourcePriority,
        netEase: SourceProvider? = null,
        lx: SourceProvider? = null,
        unblock: SourceProvider? = null,
    ) = PrioritySourceResolver(
        buildMap {
            netEase?.let { put(NetEase, it) }
            lx?.let { put(LxGroup, it) }
            unblock?.let { put(Unblock, it) }
        },
        FakeConfig(priority),
    )

    private fun request(skip: Set<SourceEntry> = emptySet()) =
        SourceRequest(mediaId = "1", quality = "exhigh", excluded = emptySet(), target = { null }, skip = skip)

    private fun candidate(entry: SourceEntry) = SourceCandidate(
        url = "https://example.test/${entry.name}",
        identity = entry.name.lowercase(),
        cacheKeySuffix = "|${entry.name.lowercase()}",
        source = PlaybackSourceInfo(entry.label, null),
        ttlMs = 60_000,
        entry = entry,
    )

    private class FakeConfig(private val value: SourcePriority) : SourcePriorityConfigSource {
        override suspend fun priority(): SourcePriority = value
    }

    private class FakeProvider(private val answer: suspend () -> SourceCandidate?) : SourceProvider {
        var calls = 0
            private set

        override suspend fun resolve(request: SourceRequest): SourceCandidate? {
            calls++
            return answer()
        }
    }
}
