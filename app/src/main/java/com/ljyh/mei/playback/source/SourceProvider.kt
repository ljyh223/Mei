package com.ljyh.mei.playback.source

import com.ljyh.unblockneteasemusic.model.MusicTrack

/**
 * One resolution attempt for a single song. [target] is memoised by the caller, so a chain that
 * asks two nodes for the song metadata only performs the lookup once.
 */
class SourceRequest(
    val mediaId: String,
    val quality: String,
    val excluded: Set<String>,
    val target: suspend () -> MusicTrack?,
    /** Nodes the recovery policy already ruled out for this attempt, e.g. a refreshed NetEase URL. */
    val skip: Set<SourceEntry> = emptySet(),
)

/**
 * A playable stream that already passed its provider's own audio checks: NetEase duration and
 * preview rules, LX extractor probing, unblock duration matching. The chain must not re-probe it.
 *
 * [cacheKeySuffix] reproduces the existing per-source cache namespace; official audio keeps the
 * unqualified key.
 */
data class SourceCandidate(
    val url: String,
    val identity: String,
    val cacheKeySuffix: String,
    val source: PlaybackSourceInfo,
    val ttlMs: Long,
    val entry: SourceEntry,
    val headers: Map<String, String> = emptyMap(),
)

interface SourceProvider {
    suspend fun resolve(request: SourceRequest): SourceCandidate?
}
