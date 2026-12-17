package com.ljyh.mei.playback.source

import com.ljyh.mei.playback.source.lx.AudioUrlProbe
import com.ljyh.mei.playback.source.lx.PreviewPolicy
import com.ljyh.mei.playback.source.lx.sourceDisplayName
import com.ljyh.unblockneteasemusic.model.PlayableAudio
import com.ljyh.unblockneteasemusic.unblock.UnblockResolver
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import kotlin.math.abs

/**
 * Legacy QQ / Kuwo / Mig performance resolvers. The 15s budget and the real-duration match stay as
 * they were; only the surrounding branch moved out of MediaUriProvider.
 *
 * These resolvers hand back a plain URL with no quality declaration, so the candidate reports
 * `tier = null` and the chain only counts it for the bottom quality step.
 */
class UnblockSourceProvider @Inject constructor(
    private val unblockResolver: UnblockResolver,
    private val probe: AudioUrlProbe,
) : SourceProvider {

    override suspend fun resolve(request: SourceRequest): SourceCandidate? {
        val target = request.target() ?: return null
        val audio = withTimeoutOrNull(15_000) {
            unblockResolver.resolve(target) { candidate ->
                if (candidate.identity() in request.excluded) false else {
                    val duration = probe.durationMs(candidate.url)
                    duration != null && !PreviewPolicy.isPreview(duration) &&
                        (target.durationMs <= 0 || abs(target.durationMs - duration) <= 15_000)
                }
            }
        } ?: return null
        val identity = audio.identity()
        return SourceCandidate(
            url = audio.url,
            identity = identity,
            cacheKeySuffix = "|$identity",
            source = PlaybackSourceInfo("解灰 · ${sourceDisplayName(audio.track.id.source)}", null),
            ttlMs = 2 * 60_000,
            entry = SourceEntry.Unblock,
            tier = null,
        )
    }

    private fun PlayableAudio.identity(): String = "legacy|${track.id.source}|${track.id.value}"
}
