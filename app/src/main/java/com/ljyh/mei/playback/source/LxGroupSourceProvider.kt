package com.ljyh.mei.playback.source

import com.ljyh.mei.playback.source.lx.LxScriptStore
import com.ljyh.mei.playback.source.lx.LxSourceResolver
import com.ljyh.mei.playback.source.lx.sourceDisplayName
import javax.inject.Inject

/**
 * The whole configured LX script group as one chain node. Staggering, concurrency, the 18s budget,
 * audio probing and script ordering all stay inside [LxSourceResolver]; this provider only forwards
 * the quality steps the chain allows, so a script cannot quietly downshift past the chain policy.
 */
class LxGroupSourceProvider @Inject constructor(
    private val lxSources: LxSourceResolver,
    private val scriptStore: LxScriptStore,
) : SourceProvider {

    override suspend fun resolve(request: SourceRequest): SourceCandidate? {
        val target = request.target() ?: return null
        val types = request.tiers.map { it.lxType }
        val audio = lxSources.resolve(target, types, request.excluded) ?: return null
        val scriptName = scriptStore.snapshot().firstOrNull { it.id == audio.scriptId }?.name ?: "自定义音源"
        val tier = QualityTier.fromLx(audio.quality)
        return SourceCandidate(
            url = audio.url,
            identity = audio.identity,
            cacheKeySuffix = "|lx:${audio.identity}",
            source = PlaybackSourceInfo(
                name = "$scriptName · ${sourceDisplayName(audio.source)}",
                quality = audio.quality,
                declaredTier = tier,
            ),
            ttlMs = 2 * 60_000,
            entry = SourceEntry.LxGroup,
            tier = tier,
            fileType = audio.fileType,
        )
    }
}
