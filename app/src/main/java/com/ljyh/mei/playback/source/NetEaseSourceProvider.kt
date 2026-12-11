package com.ljyh.mei.playback.source

import com.ljyh.mei.data.model.api.GetSongUrlV1
import com.ljyh.mei.data.network.api.ApiService
import com.ljyh.mei.playback.source.lx.AudioUrlProbe
import com.ljyh.mei.playback.source.lx.PreviewPolicy
import javax.inject.Inject

/**
 * Official NetEase URL. The chain decides the step, so this provider asks for the highest accepted
 * level once and then reports which level actually came back: an empty URL, a free-trial marker, a
 * missing duration, a preview-length duration or a level below the accepted floor all mean "not
 * playable here", so the chain moves on.
 */
class NetEaseSourceProvider @Inject constructor(
    private val apiService: ApiService,
    private val probe: AudioUrlProbe,
) : SourceProvider {

    override suspend fun resolve(request: SourceRequest): SourceCandidate? {
        val wanted = request.tiers.firstOrNull() ?: return null
        val response = apiService.getSongUrlV1(
            GetSongUrlV1(ids = "[${request.mediaId}]", level = wanted.neteaseLevel),
        )
        val data = response.data.firstOrNull { it.id.toString() == request.mediaId }
            ?: response.data.firstOrNull()
        val url = data?.url?.takeIf { it.isNotBlank() } ?: return null
        if (data.freeTrialInfo != null) return null
        val duration = data.time?.takeIf { it > 0 } ?: probe.durationMs(url) ?: return null
        if (PreviewPolicy.isPreview(duration)) return null

        // Trust the level the API reports over the one we asked for.
        val tier = QualityTier.fromNetease(data.level) ?: wanted
        val floor = request.tiers.minOf { it.rank }
        if (tier.rank < floor) return null
        if (request.strictQuality && tier != request.tier) return null

        return SourceCandidate(
            url = url,
            identity = NETEASE_IDENTITY,
            // Official audio keeps the unqualified full-v1 cache key.
            cacheKeySuffix = "",
            source = PlaybackSourceInfo("网易云", data.level, isNetease = true, declaredTier = tier),
            ttlMs = 10 * 60_000,
            entry = SourceEntry.NetEase,
            tier = tier,
        )
    }

    private companion object {
        const val NETEASE_IDENTITY = "netease"
    }
}
