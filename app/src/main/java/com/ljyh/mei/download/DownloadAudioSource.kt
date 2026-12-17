package com.ljyh.mei.download

import com.ljyh.mei.constants.DownloadQuality
import com.ljyh.mei.data.model.room.DownloadTask
import com.ljyh.mei.playback.source.QualityTier
import com.ljyh.mei.playback.source.ResolvedMediaUri
import com.ljyh.mei.playback.source.SourceCandidate

internal data class DownloadAudioSource(
    val url: String,
    val fileType: String,
    val tier: QualityTier?,
    val headers: Map<String, String>,
)

internal suspend fun resolveDownloadAudio(
    task: DownloadTask,
    defaultQuality: suspend () -> DownloadQuality,
    resolveOnline: suspend (String, DownloadQuality) -> SourceCandidate?,
    resolvePlugin: suspend (String, String) -> ResolvedMediaUri,
    probeFileType: suspend (String, Map<String, String>) -> String?,
): DownloadAudioSource? {
    val id = task.songId.toLongOrNull()
    val quality = DownloadQuality.entries.firstOrNull { it.name == task.requestedQuality } ?: defaultQuality()
    val online = if (id != null && id > 0) {
        resolveOnline(id.toString(), quality) ?: return null
    } else null
    val plugin = if (online == null && task.url.isBlank() && id != null && id < 0) {
        resolvePlugin(task.songId, quality.text)
    } else null
    val url = online?.url ?: plugin?.uri?.toString() ?: task.url
    if (url.isBlank()) return null
    val headers = online?.headers ?: plugin?.headers.orEmpty()
    val reportedType = when {
        online != null -> online.fileType
        plugin != null -> null
        else -> task.fileType
    }
    val fileType = DownloadFileNames.audioExtension(reportedType.orEmpty(), "")
        ?: DownloadFileNames.audioExtension(probeFileType(url, headers).orEmpty(), url)
        ?: return null
    return DownloadAudioSource(url, fileType, online?.tier, headers)
}
