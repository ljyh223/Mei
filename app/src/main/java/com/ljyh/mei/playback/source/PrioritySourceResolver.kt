package com.ljyh.mei.playback.source

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import javax.inject.Singleton

/**
 * Walks the configured chain and returns the stream that the current strategy prefers.
 *
 * - [SourceStrategy.SpeedFirst] asks every enabled node at once (staggered by chain order) so the
 *   best available answer wins. A result below the target gets a short comparison window while
 *   other nodes are pending. Playback uses the chosen stream from the start.
 * - [SourceStrategy.QualityFirst] asks one quality step at a time, from the target down, and only
 *   drops a step when the whole chain failed to produce it.
 *
 * Every provider already validated its own audio, so nothing is re-probed here, and cancellation is
 * never swallowed.
 */
@Singleton
class PrioritySourceResolver(
    private val providers: Map<SourceEntry, SourceProvider>,
    private val config: SourcePriorityConfigSource,
) {

    /** Budgets, kept settable so unit tests do not have to wait seconds for a timeout. */
    internal var timing: Timing = Timing()

    internal data class Timing(
        val staggerMs: Long = 150L,
        val speedWindowMs: Long = 800L,
        val targetBudgetMs: Long = 8_000L,
        val lowerBudgetMs: Long = 4_000L,
        val totalBudgetMs: Long = 18_000L,
    )

    suspend fun resolve(request: SourceRequest): SourceCandidate? {
        val policy = config.priority()
        val chain = policy.chain.filterNot { it in request.skip }
        if (chain.isEmpty()) return null
        return when (request.strategy ?: policy.strategy) {
            SourceStrategy.SpeedFirst -> speedFirst(chain, request, policy.minTier)
            SourceStrategy.QualityFirst -> qualityFirst(chain, request)
        }
    }

    /** First answer starts playback; near-simultaneous answers are compared by tier. */
    private suspend fun speedFirst(
        chain: List<SourceEntry>,
        request: SourceRequest,
        floor: QualityTier,
    ): SourceCandidate? = withCandidates(chain, request) { results ->
        val first = withTimeoutOrNull(timing.totalBudgetMs) { results.receiveCatching().getOrNull() }
            ?: return@withCandidates null
        val target = maxOf(request.tier, floor)
        if (first.tier?.atLeast(target) == true) return@withCandidates first

        val collected = mutableListOf(first)
        withTimeoutOrNull(timing.speedWindowMs) {
            for (candidate in results) {
                collected += candidate
                if (candidate.tier?.atLeast(target) == true) break
            }
        }
        best(collected, floor, chain)
    }

    /** The floor is a preference, not a veto: when nothing meets it, lower answers still play. */
    private fun best(
        candidates: List<SourceCandidate>,
        floor: QualityTier,
        chain: List<SourceEntry>,
    ): SourceCandidate {
        val eligible = candidates.filter { it.tier.meets(floor) }
        val pool = eligible.ifEmpty { candidates }
        return pool.maxWithOrNull(
            compareBy<SourceCandidate> { it.tier?.rank ?: 0 }
                .thenBy { -chain.indexOf(it.entry) },
        ) ?: pool.first()
    }

    /** Quality first: one step at a time, the target step gets the longer budget. */
    private suspend fun qualityFirst(
        chain: List<SourceEntry>,
        request: SourceRequest,
    ): SourceCandidate? {
        val tiers = request.tiers.sortedByDescending { it.rank }
        tiers.forEachIndexed { index, tier ->
            val budget = if (index == 0) timing.targetBudgetMs else timing.lowerBudgetMs
            raceTier(chain, request, tier, budget)?.let { return it }
        }
        return null
    }

    private suspend fun raceTier(
        chain: List<SourceEntry>,
        request: SourceRequest,
        tier: QualityTier,
        budgetMs: Long,
    ): SourceCandidate? {
        val strict = request.copy(tier = tier, acceptedTiers = listOf(tier), strictQuality = true)
        return withCandidates(chain, strict) { results ->
            withTimeoutOrNull(budgetMs) {
                var match: SourceCandidate? = null
                for (candidate in results) {
                    if (candidate.tier == tier || (candidate.tier == null && tier == QualityTier.Low)) {
                        match = candidate
                        break
                    }
                }
                match
            }
        }
    }

    private suspend fun withCandidates(
        chain: List<SourceEntry>,
        request: SourceRequest,
        choose: suspend (ReceiveChannel<SourceCandidate>) -> SourceCandidate?,
    ): SourceCandidate? = coroutineScope {
        val scopeJob = coroutineContext[Job]!!
        val results = Channel<SourceCandidate>(Channel.UNLIMITED)
        val jobs = chain.mapIndexed { index, entry ->
            launch {
                try {
                    delay(index * timing.staggerMs)
                    ask(entry, request)?.let { results.trySend(it) }
                } catch (cancelled: CancellationException) {
                    // Preserve a provider's own cancellation, including when no result was sent.
                    if (coroutineContext[Job]?.isCancelled != true) scopeJob.cancel(CancellationException("source aborted", cancelled))
                    throw cancelled
                }
            }
        }
        val closeWhenDone = launch {
            jobs.joinAll()
            results.close()
        }
        try {
            choose(results)
        } finally {
            jobs.forEach { it.cancel() }
            closeWhenDone.cancel()
            results.close()
        }
    }

    private suspend fun ask(entry: SourceEntry, request: SourceRequest): SourceCandidate? {
        val provider = providers[entry] ?: return null
        return try {
            provider.resolve(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // Never put signed URLs or script code into logs.
            Timber.tag("AudioSource").w("Source %s failed: %s", entry.name, error.javaClass.simpleName)
            null
        }
    }

}
