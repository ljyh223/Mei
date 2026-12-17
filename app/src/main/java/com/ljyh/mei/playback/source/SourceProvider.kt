package com.ljyh.mei.playback.source

import com.ljyh.unblockneteasemusic.model.MusicTrack

/**
 * One resolution attempt for a single song. [target] is memoised by the caller, so a chain that
 * asks two nodes for the song metadata only performs the lookup once.
 *
 * The chain owns the quality decision: [tier] is what the user wants, [acceptedTiers] what this
 * attempt may return, and [strictQuality] forbids a provider from silently dropping a step.
 */
data class SourceRequest(
    val mediaId: String,
    val requestedQuality: String,
    val excluded: Set<String>,
    val target: suspend () -> MusicTrack?,
    /** Nodes the recovery policy already ruled out for this attempt, e.g. a refreshed NetEase URL. */
    val skip: Set<SourceEntry> = emptySet(),
    val tier: QualityTier = QualityTier.High,
    /** Null means "every step down to the bottom", i.e. a provider may downscale on its own. */
    val acceptedTiers: List<QualityTier>? = null,
    val strictQuality: Boolean = false,
    /** Overrides the configured strategy for this one request (downloads, lossless playback). */
    val strategy: SourceStrategy? = null,
) {
    /** Accepted steps, highest first. */
    val tiers: List<QualityTier>
        get() = acceptedTiers?.takeIf { it.isNotEmpty() } ?: QualityTier.descendingTo(tier)
}

/**
 * A playable stream that already passed its provider's own audio checks: NetEase duration and
 * preview rules, LX extractor probing, unblock duration matching. The chain must not re-probe it.
 *
 * [cacheKeySuffix] reproduces the existing per-source cache namespace; official audio keeps the
 * unqualified key. [tier] is the provider's own claim for this stream, null when it cannot tell
 * (the unblock resolvers return a plain URL).
 */
data class SourceCandidate(
    val url: String,
    val identity: String,
    val cacheKeySuffix: String,
    val source: PlaybackSourceInfo,
    val ttlMs: Long,
    val entry: SourceEntry,
    val tier: QualityTier? = null,
    val headers: Map<String, String> = emptyMap(),
    val fileType: String? = null,
)

interface SourceProvider {
    suspend fun resolve(request: SourceRequest): SourceCandidate?
}
