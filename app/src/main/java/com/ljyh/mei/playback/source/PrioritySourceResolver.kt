package com.ljyh.mei.playback.source

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import javax.inject.Singleton

/**
 * Walks the configured chain and returns the stream that the current strategy prefers.
 *
 * - [SourceStrategy.SpeedFirst] asks every enabled node at once (staggered by chain order) so the
 *   first playable answer starts playback; results that arrive within [SPEED_WINDOW_MS] of it are
 *   compared and the highest tier wins, but a later result never replaces what is already playing.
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
    ): SourceCandidate? = coroutineScope {
        val scopeJob = coroutineContext[Job]!!
        val results = Channel<SourceCandidate>(Channel.UNLIMITED)
        val jobs = chain.mapIndexed { index, entry ->
            launch {
                try {
                    delay(index * timing.staggerMs)
                    ask(entry, request)?.let { results.trySend(it) }
                } catch (cancelled: CancellationException) {
                    // A provider that aborts must not look like a node without an answer.
                    if (coroutineContext[Job]?.isCancelled != true) scopeJob.cancel(CancellationException("source aborted", cancelled))
                    throw cancelled
                }
            }
        }
        try {
            val first = withTimeoutOrNull(timing.totalBudgetMs) { results.receive() }
                ?: return@coroutineScope null
            val collected = mutableListOf(first)
            // Keep collecting only for the short comparison window.
            withTimeoutOrNull(timing.speedWindowMs) {
                while (true) collected += results.receive()
            }
            best(collected, floor, chain)
        } finally {
            jobs.forEach { it.cancel() }
            results.close()
        }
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
    ): SourceCandidate? = coroutineScope {
        val scopeJob = coroutineContext[Job]!!
        val strict = request.copy(tier = tier, acceptedTiers = listOf(tier), strictQuality = true)
        val results = Channel<SourceCandidate>(Channel.UNLIMITED)
        val jobs = chain.mapIndexed { index, entry ->
            launch {
                try {
                    delay(index * timing.staggerMs)
                    val candidate = ask(entry, strict) ?: return@launch
                    // A node that cannot state its tier (unblock) only counts for the bottom step.
                    val acceptable = candidate.tier == tier ||
                        (candidate.tier == null && tier == QualityTier.Low)
                    if (acceptable) results.trySend(candidate)
                } catch (cancelled: CancellationException) {
                    if (coroutineContext[Job]?.isCancelled != true) scopeJob.cancel(CancellationException("source aborted", cancelled))
                    throw cancelled
                }
            }
        }
        try {
            withTimeoutOrNull(budgetMs) { results.receive() }
        } finally {
            jobs.forEach { it.cancel() }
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
