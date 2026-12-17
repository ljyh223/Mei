package com.ljyh.mei.playback.source

import com.ljyh.mei.data.model.response.SongUrl
import com.ljyh.mei.playback.source.lx.AudioUrlProbe
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class NetEaseSourceProviderTest {
    @Test fun specializedLevelsAreSentToNetEaseUnchanged() = runBlocking {
        val requested = mutableListOf<String>()
        val provider = NetEaseSourceProvider(
            fetchUrl = { request ->
                requested += request.level
                reply(request.level)
            },
            probe = AudioUrlProbe(),
        )
        val levels = listOf("jyeffect", "sky", "jymaster")
        for (level in levels) {
            val result = provider.resolve(request(level, QualityTier.HiRes))
            assertEquals(QualityTier.HiRes, result?.tier)
            assertEquals("flac", result?.fileType)
        }
        assertEquals(levels, requested)
    }

    @Test fun unavailableMasterFallsBackToHiResBeforeMovingDownAnotherTier() = runBlocking {
        val requested = mutableListOf<String>()
        val provider = NetEaseSourceProvider(
            fetchUrl = { request ->
                requested += request.level
                if (request.level == "jymaster") SongUrl() else reply(request.level)
            },
            probe = AudioUrlProbe(),
        )
        assertEquals(QualityTier.HiRes, provider.resolve(request("jymaster", QualityTier.HiRes))?.tier)
        assertEquals(listOf("jymaster", "hires"), requested)
        requested.clear()
        assertEquals(QualityTier.Lossless, provider.resolve(request("jymaster", QualityTier.Lossless))?.tier)
        assertEquals(listOf("lossless"), requested)
    }

    private fun reply(level: String) = SongUrl(
        data = listOf(SongUrl.Data(id = 1, url = "https://example.test/audio", time = 90_000, level = level, encodeType = "flac")),
    )

    private fun request(level: String, tier: QualityTier) = SourceRequest(
        mediaId = "1",
        requestedQuality = level,
        excluded = emptySet(),
        target = { null },
        tier = tier,
        acceptedTiers = listOf(tier),
        strictQuality = true,
    )
}
