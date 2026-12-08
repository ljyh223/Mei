package com.ljyh.mei.playback.source

import com.ljyh.mei.data.model.api.GetSongUrlV1
import com.ljyh.mei.data.network.api.ApiService
import com.ljyh.mei.playback.source.lx.AudioUrlProbe
import com.ljyh.mei.playback.source.lx.PreviewPolicy
import javax.inject.Inject

/**
 * Official NetEase URL, extracted unchanged from the previous inline branch: an empty URL, a
 * free-trial marker, a missing duration or a preview-length duration all mean "not playable here",
 * so the chain moves on.
 */
class NetEaseSourceProvider @Inject constructor(
    private val apiService: ApiService,
    private val probe: AudioUrlProbe,
) : SourceProvider {

    override suspend fun resolve(request: SourceRequest): SourceCandidate? {
        val response = apiService.getSongUrlV1(GetSongUrlV1(ids = "[${request.mediaId}]", level = request.quality))
        val data = response.data.firstOrNull { it.id.toString() == request.mediaId } ?: response.data.firstOrNull()
        val url = data?.url?.takeIf { it.isNotBlank() } ?: return null
        if (data.freeTrialInfo != null) return null
        val duration = data.time?.takeIf { it > 0 } ?: probe.durationMs(url) ?: return null
        if (PreviewPolicy.isPreview(duration)) return null
        return SourceCandidate(
            url = url,
            identity = NETEASE_IDENTITY,
            // Official audio keeps the unqualified full-v1 cache key.
            cacheKeySuffix = "",
            source = PlaybackSourceInfo("网易云", data.level, isNetease = true),
            ttlMs = 10 * 60_000,
            entry = SourceEntry.NetEase,
        )
    }

    private companion object {
        const val NETEASE_IDENTITY = "netease"
    }
}
