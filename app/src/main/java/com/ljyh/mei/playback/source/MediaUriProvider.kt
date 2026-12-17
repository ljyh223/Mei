package com.ljyh.mei.playback.source

import android.net.Uri
import androidx.core.net.toUri
import com.ljyh.mei.constants.DownloadQuality
import com.ljyh.mei.data.model.api.GetSongDetails
import com.ljyh.mei.data.network.api.ApiService
import com.ljyh.mei.di.repository.SongRepository
import com.ljyh.mei.playback.source.lx.LxScriptStore
import com.ljyh.mei.playback.source.lx.SourceRecoveryPolicy
import com.ljyh.mei.playback.source.musicfree.MusicFreeStore
import com.ljyh.mei.playback.source.musicfree.musicFreePlaybackQuality
import com.ljyh.unblockneteasemusic.model.MusicAlbum
import com.ljyh.unblockneteasemusic.model.MusicArtist
import com.ljyh.unblockneteasemusic.model.MusicTrack
import com.ljyh.unblockneteasemusic.model.TrackId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

class SourceNotFoundException(message: String) : IOException(message)
data class ResolvedMediaUri(val uri: Uri, val cacheKey: String, val headers: Map<String, String> = emptyMap())

/**
 * What the player screen shows. [declaredTier] is what the source claimed; [actualTier] is what the
 * decoder really produced, and the label must follow the latter so a 128 kbit/s MP3 served for a
 * lossless request never reads "无损".
 */
data class PlaybackSourceInfo(
    val name: String,
    val quality: String?,
    val isNetease: Boolean = false,
    val declaredTier: QualityTier? = null,
    val actualTier: QualityTier? = null,
    /** What the player asked for, so a fallback can be explained instead of silently shown. */
    val requestedTier: QualityTier? = null,
) {
    val tier: QualityTier? get() = actualTier ?: declaredTier

    /** True when the stream ended up below what the user selected. */
    val fellBack: Boolean
        get() {
            val actual = tier ?: return false
            val wanted = requestedTier ?: return false
            return actual.rank < wanted.rank
        }
}

@Singleton
class MediaUriProvider @Inject constructor(
    private val apiService: ApiService,
    private val songRepository: SongRepository,
    private val scriptStore: LxScriptStore,
    private val musicFree: MusicFreeStore,
    private val priorityResolver: PrioritySourceResolver,
    private val priorityConfig: SourcePriorityConfigStore,
) {
    private data class CachedUrl(
        val url: String, val expiresAtMs: Long, val playbackCacheKey: String,
        val identity: String, val source: PlaybackSourceInfo, val recoveryKey: String,
        val headers: Map<String, String> = emptyMap(),
        val entry: SourceEntry = SourceEntry.NetEase,
        /** NetEase precedes [entry] in the chain, so a failure here means it was already asked. */
        val neteaseTriedFirst: Boolean = false,
    )
    private val urlCache = ConcurrentHashMap<String, CachedUrl>()
    private val lastResolved = ConcurrentHashMap<String, CachedUrl>()
    private val recovery = SourceRecoveryPolicy()
    private val resolutionLocks = Array(64) { Mutex() }
    private val _sourceInfo = MutableStateFlow<Map<String, PlaybackSourceInfo>>(emptyMap())
    val sourceInfo = _sourceInfo.asStateFlow()

    /** Only the unqualified full-v1 cache key belongs to official audio; fallback keys include a source suffix. */
    suspend fun recordFullyCachedPlayback(mediaId: String) {
        val localPath = songRepository.getSong(mediaId).firstOrNull()?.path
            ?: songRepository.getSong("local_$mediaId").firstOrNull()?.path
        val local = localPath != null && (localPath.startsWith("content://") || File(localPath).exists())
        val official = !local && mediaId.toLongOrNull()?.let { it > 0 } == true
        _sourceInfo.update { it + (mediaId to PlaybackSourceInfo(if (official) "网易云" else "本地", null, official)) }
    }

    suspend fun resolveMediaUri(mediaId: String, quality: String): Uri = resolveMedia(mediaId, quality, recordPlayback = false).uri

    suspend fun resolveMedia(mediaId: String, quality: String, recordPlayback: Boolean = true): ResolvedMediaUri {
        val baseKey = "$mediaId|${quality.lowercase()}|full-v1"
        val localPath = songRepository.getSong(mediaId).firstOrNull()?.path
            ?: songRepository.getSong("local_$mediaId").firstOrNull()?.path
        if (localPath != null && (localPath.startsWith("content://") || File(localPath).exists())) {
            if (recordPlayback) _sourceInfo.update { it + (mediaId to PlaybackSourceInfo("本地", null)) }
            return ResolvedMediaUri(if (localPath.startsWith("content://")) Uri.parse(localPath) else Uri.fromFile(File(localPath)), baseKey)
        }
        if (mediaId.toLongOrNull()?.let { it < 0 } == true) {
            val audio = musicFree.resolve(mediaId, quality)
            val track = musicFree.trackFor(mediaId) ?: throw SourceNotFoundException("MusicFree 歌曲信息已失效")
            val plugin = musicFree.snapshot().firstOrNull { it.id == track.pluginId }
            return selected(mediaId, CachedUrl(
                audio.url, System.currentTimeMillis() + 60_000, baseKey, "musicfree",
                PlaybackSourceInfo(
                    "MusicFree · ${plugin?.name.orEmpty()}",
                    musicFreePlaybackQuality(audio.quality),
                    declaredTier = QualityTier.fromLx(audio.quality),
                ),
                "musicfree|$mediaId", audio.headers,
            ), recordPlayback)
        }
        val chain = priorityConfig.priority().chain
        // Only a chain containing the LX node reads script state; changing it invalidates this URL.
        val scripts = if (SourceEntry.LxGroup in chain) scriptStore.snapshot() else emptyList()
        val revision = scripts.joinToString { "${it.id}:${it.enabled}" }.hashCode()
        val signature = chain.joinToString(",") { it.name }
        val lookupKey = "$baseKey|$signature|$revision"
        // Exclusions and the refresh counter belong to one chain order, exactly like the old mode.
        val recoveryKey = "$mediaId|$signature"
        fun cached(): ResolvedMediaUri? = urlCache[lookupKey]?.takeIf { it.expiresAtMs > System.currentTimeMillis() }?.let {
            selected(mediaId, it, recordPlayback)
        }
        cached()?.let { return it }
        return resolutionLocks[Math.floorMod(lookupKey.hashCode(), resolutionLocks.size)].withLock {
            cached()?.let { return@withLock it }
            val (skipNetease, excluded) = recovery.snapshot(recoveryKey)
            try {
                val tier = QualityTier.fromRequested(quality)
                // Lossless and above is an explicit quality request: wait for it instead of
                // letting a fast 320k answer win the race.
                val strategy = if (tier.rank >= QualityTier.Lossless.rank) SourceStrategy.QualityFirst else null
                val request = SourceRequest(
                    mediaId = mediaId,
                    requestedQuality = quality,
                    excluded = excluded,
                    target = memoizedTarget(mediaId),
                    skip = if (skipNetease) setOf(SourceEntry.NetEase) else emptySet(),
                    tier = tier,
                    acceptedTiers = QualityTier.descendingTo(tier),
                    strictQuality = false,
                    strategy = strategy,
                )
                val candidate = priorityResolver.resolve(request) ?: throw SourceNotFoundException(
                    if (chain == listOf(SourceEntry.NetEase)) "网易云暂无可播放的完整音频，备用音源已关闭"
                    else "音源链未找到可播放的完整音频"
                )
                val resolved = CachedUrl(
                    url = candidate.url,
                    expiresAtMs = System.currentTimeMillis() + candidate.ttlMs,
                    playbackCacheKey = baseKey + candidate.cacheKeySuffix,
                    identity = candidate.identity,
                    source = candidate.source.copy(requestedTier = tier),
                    recoveryKey = recoveryKey,
                    headers = candidate.headers,
                    entry = candidate.entry,
                    neteaseTriedFirst = chain.indexOf(SourceEntry.NetEase) < chain.indexOf(candidate.entry),
                )
                urlCache[lookupKey] = resolved
                selected(mediaId, resolved, recordPlayback)
            } catch (c: CancellationException) { throw c }
            catch (e: SourceNotFoundException) { throw e }
            catch (e: Exception) {
                // Never put signed URLs, script code or credentials into logs/errors.
                Timber.tag("AudioSource").w("Resolution failed: id=%s type=%s", mediaId, e.javaClass.simpleName)
                throw IOException("获取播放地址失败", e)
            }
        }
    }

    private fun selected(mediaId: String, cached: CachedUrl, recordPlayback: Boolean): ResolvedMediaUri {
        if (!recordPlayback) return ResolvedMediaUri(cached.url.toUri(), cached.playbackCacheKey, cached.headers)
        lastResolved[mediaId] = cached
        _sourceInfo.update { it + (mediaId to cached.source) }
        if (lastResolved.size > 128) {
            lastResolved.keys.firstOrNull { it != mediaId }?.let { old ->
                lastResolved.remove(old)
                _sourceInfo.update { it - old }
            }
        }
        if (urlCache.size > 256) urlCache.keys.firstOrNull()?.let { urlCache.remove(it) }
        return ResolvedMediaUri(cached.url.toUri(), cached.playbackCacheKey, cached.headers)
    }

    /** First refresh the official URL once; then exclude failing candidates and try other sources. */
    fun recoverAfterError(mediaId: String): Boolean {
        val previous = lastResolved.remove(mediaId) ?: return false
        invalidateRemoteUrl(mediaId)
        // Skip NetEase on the next attempt only when it was already asked and could not play.
        return recovery.failed(previous.recoveryKey, previous.identity, previous.neteaseTriedFirst)
    }

    fun invalidateRemoteUrl(mediaId: String) {
        urlCache.keys.removeIf { it.startsWith("$mediaId|") }
        musicFree.invalidate(mediaId)
    }

    /**
     * Called once the player has actually decoded the stream: from that moment the quality label
     * describes the audio instead of the source's claim.
     */
    fun updateActualTier(mediaId: String, tier: QualityTier?) {
        if (tier == null) return
        _sourceInfo.update { map ->
            val info = map[mediaId] ?: return@update map
            if (info.actualTier == tier) map else map + (mediaId to info.copy(actualTier = tier))
        }
        lastResolved[mediaId]?.let { cached ->
            if (cached.source.actualTier != tier) {
                lastResolved[mediaId] = cached.copy(source = cached.source.copy(actualTier = tier))
            }
        }
    }

    /**
     * Downloads use their own quality-first walk: the selected step is tried first, then the chain
     * steps down one at a time but never below [floor]. Returning null means no node could deliver
     * anything at or above the floor, and the caller must fail the song rather than write a file
     * whose quality nobody asked for.
     */
    suspend fun resolveForDownload(
        mediaId: String,
        quality: DownloadQuality,
        floor: QualityTier = QualityTier.High,
    ): SourceCandidate? {
        val target = QualityTier.fromDownloadQuality(quality)
        val bottom = if (target.rank < floor.rank) target else floor
        val request = SourceRequest(
            mediaId = mediaId,
            requestedQuality = quality.text,
            excluded = emptySet(),
            target = memoizedTarget(mediaId),
            tier = target,
            acceptedTiers = QualityTier.downloadTiers(target, bottom),
            strategy = SourceStrategy.QualityFirst,
        )
        return try {
            priorityResolver.resolve(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.tag("AudioSource").w("Download resolution failed: id=%s type=%s", mediaId, error.javaClass.simpleName)
            null
        }
    }

    suspend fun externalDetails(ids: List<String>): List<com.ljyh.mei.data.model.domain.MediaMetadata> =
        ids.mapNotNull { musicFree.trackFor(it)?.metadata() }

    internal fun retainMusicFreeQueue(ids: Collection<String>) = musicFree.retainQueuedTracks(ids)

    /** Both the LX group and unblocking need the same track metadata; the chain asks at most once. */
    private fun memoizedTarget(mediaId: String): suspend () -> MusicTrack? {
        var cached: MusicTrack? = null
        var loaded = false
        return {
            if (!loaded) {
                cached = target(mediaId)
                loaded = true
            }
            cached
        }
    }

    private suspend fun target(mediaId: String): MusicTrack? {
        val song = apiService.getSongDetail(GetSongDetails(mediaId)).songs.firstOrNull { it.id.toString() == mediaId } ?: return null
        return MusicTrack(TrackId("netease", mediaId), song.name,
            song.ar.mapNotNull { a -> a.name?.takeIf(String::isNotBlank)?.let { MusicArtist(it, a.Id.toString()) } },
            MusicAlbum(song.al.name.orEmpty(), song.al.Id.toString()), song.dt)
    }
}
