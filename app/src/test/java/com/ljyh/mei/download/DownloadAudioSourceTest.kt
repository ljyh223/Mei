package com.ljyh.mei.download

import com.ljyh.mei.constants.DownloadQuality
import com.ljyh.mei.data.model.room.DownloadTask
import com.ljyh.mei.playback.source.PlaybackSourceInfo
import com.ljyh.mei.playback.source.PrioritySourceResolver
import com.ljyh.mei.playback.source.QualityTier
import com.ljyh.mei.playback.source.SourceCandidate
import com.ljyh.mei.playback.source.SourceEntry
import com.ljyh.mei.playback.source.SourcePriority
import com.ljyh.mei.playback.source.SourcePriorityConfigSource
import com.ljyh.mei.playback.source.SourceProvider
import com.ljyh.mei.playback.source.SourceRequest
import com.ljyh.mei.playback.source.SourceStrategy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadAudioSourceTest {
    @Test fun taskWithoutOfficialUrlDownloadsFromLxAtTheSavedQuality() = runBlocking {
        val requests = mutableListOf<QualityTier>()
        val resolver = PrioritySourceResolver(
            providers = mapOf(
                SourceEntry.NetEase to object : SourceProvider {
                    override suspend fun resolve(request: SourceRequest): SourceCandidate? = null
                },
                SourceEntry.LxGroup to object : SourceProvider {
                    override suspend fun resolve(request: SourceRequest): SourceCandidate? {
                        requests += request.tier
                        return if (request.tier == QualityTier.High) mp3.copy(fileType = "mp3") else null
                    }
                },
            ),
            config = object : SourcePriorityConfigSource {
                override suspend fun priority() = SourcePriority()
            },
        ).apply { timing = timing.copy(staggerMs = 0) }
        val audio = resolveDownloadAudio(
            task = DownloadTask(songId = "42", requestedQuality = "LOSSLESS"),
            defaultQuality = { error("queued quality must win over the current default") },
            resolveOnline = { id, quality ->
                val tier = QualityTier.fromDownloadQuality(quality)
                resolver.resolve(SourceRequest(id, quality.text, emptySet(), { null }, tier = tier, strategy = SourceStrategy.QualityFirst))
            },
            resolvePlugin = { _, _ -> error("official id should use the chain") },
            probeFileType = { _, _ -> error("LX already inspected the audio") },
        )
        assertEquals(listOf(QualityTier.Lossless, QualityTier.High), requests)
        assertEquals("mp3", audio?.fileType)
        assertEquals(QualityTier.High, audio?.tier)
    }

    @Test fun replacementStreamDoesNotInheritTheOldFileType() = runBlocking {
        val result = resolveDownloadAudio(
            task = DownloadTask(songId = "42", url = "https://example.test/old.flac", fileType = "flac"),
            defaultQuality = { DownloadQuality.LOSSLESS },
            resolveOnline = { _, quality -> assertEquals(DownloadQuality.LOSSLESS, quality); mp3 },
            resolvePlugin = { _, _ -> error("official id should use the chain") },
            probeFileType = { url, headers ->
                assertEquals(mp3.url, url)
                assertEquals(mp3.headers, headers)
                "mp3"
            },
        )
        assertEquals("mp3", result?.fileType)
        assertEquals(mp3.headers, result?.headers)
    }

    @Test fun anExhaustedOnlineChainDoesNotReuseAPreviouslyQueuedUrl() = runBlocking {
        val result = resolveDownloadAudio(
            task = DownloadTask(songId = "42", url = "https://example.test/old.flac", fileType = "flac"),
            defaultQuality = { DownloadQuality.LOSSLESS },
            resolveOnline = { _, _ -> null },
            resolvePlugin = { _, _ -> error("official id should use the chain") },
            probeFileType = { _, _ -> error("old URL must not be probed") },
        )
        assertNull(result)
    }

    private val mp3 = SourceCandidate(
        url = "https://example.test/stream?id=42",
        identity = "test",
        cacheKeySuffix = "|test",
        source = PlaybackSourceInfo("LX", "320k"),
        ttlMs = 1_000,
        entry = SourceEntry.LxGroup,
        tier = QualityTier.High,
        headers = mapOf("Referer" to "https://example.test/"),
    )
}
