package com.ljyh.mei.download

import android.content.Context
import androidx.core.net.toUri
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.ljyh.mei.AppContext
import com.ljyh.mei.constants.DownloadQuality
import com.ljyh.mei.constants.DownloadQualityKey
import com.ljyh.mei.data.model.domain.MediaMetadata
import com.ljyh.mei.data.model.room.DownloadStatus
import com.ljyh.mei.data.model.room.DownloadTask
import com.ljyh.mei.di.AppDatabase
import com.ljyh.mei.utils.preferences.dataStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import timber.log.Timber

object DownloadManager {
    private const val WORK_NAME_PREFIX = "download_playlist_"

    fun getDefaultDownloadPath(): String {
        return "Music/Mei"
    }

    suspend fun enqueueTracks(
        context: Context,
        tracks: List<MediaMetadata>,
        playlistName: String,
        quality: DownloadQuality,
        playlistId: String = "",
        downloadPath: String = getDefaultDownloadPath(),
        saveSeparateLyrics: Boolean = false,
    ) = enqueue(
        context = context,
        songs = tracks.map { track ->
            SongDownloadInfo(
                songId = track.id.toString(),
                url = null,
                songTitle = track.title,
                songArtist = track.artists.map { it.name },
                songAlbum = track.album.title,
                songCover = track.coverUrl,
                duration = track.duration,
            )
        },
        playlistName = playlistName,
        quality = quality,
        playlistId = playlistId,
        downloadPath = downloadPath,
        saveSeparateLyrics = saveSeparateLyrics,
    )

    internal suspend fun defaultQuality(context: Context): DownloadQuality {
        val saved = context.dataStore.data.first()[DownloadQualityKey]
        return DownloadQuality.entries.firstOrNull { it.name == saved } ?: DownloadQuality.EXHIGH
    }

    private suspend fun enqueue(
        context: Context,
        songs: List<SongDownloadInfo>,
        playlistName: String,
        quality: DownloadQuality,
        playlistId: String = "",
        downloadPath: String = getDefaultDownloadPath(),
        saveSeparateLyrics: Boolean = false,
    ) {
        DownloadWorker.createNotificationChannel(context)

        withContext(Dispatchers.IO) {
            val db = AppDatabase.getDatabase(context)

            val uniqueWorkName = WORK_NAME_PREFIX + playlistId.ifEmpty { System.currentTimeMillis().toString() }

            val tasks = songs.map { info ->
                DownloadTask(
                    songId = info.songId,
                    url = info.url ?: "",
                    fileName = "",
                    fileType = info.fileType.ifBlank {
                        val pathWithoutQuery = (info.url ?: "").substringBefore("?")
                        val lastSegment = pathWithoutQuery.substringAfterLast("/")
                        lastSegment.substringAfterLast(".", "")
                    },
                    status = DownloadStatus.PENDING,
                    progress = 0,
                    songTitle = info.songTitle,
                    songArtist = info.songArtist.joinToString("/"),
                    songAlbum = info.songAlbum,
                    songCover = info.songCover,
                    quality = "",
                    requestedQuality = quality.name,
                    saveSeparateLyrics = saveSeparateLyrics,
                    createdAt = System.currentTimeMillis(),
                    updatedAt = System.currentTimeMillis()
                )
            }

            db.downloadDao().insertAll(tasks)

            val songIdsJson = DownloadSongIdsCodec.encode(songs.map { it.songId })

            val workRequest = OneTimeWorkRequestBuilder<DownloadWorker>()
                .addTag("download")
                .addTag(uniqueWorkName)
                .setInputData(
                    androidx.work.Data.Builder()
                        .putString(DownloadWorker.KEY_SONG_IDS, songIdsJson)
                        .putString(DownloadWorker.KEY_PLAYLIST_NAME, playlistName)
                        .putString(DownloadWorker.KEY_DOWNLOAD_PATH, downloadPath)
                        .putBoolean(DownloadWorker.KEY_SAVE_SEPARATE_LYRICS, saveSeparateLyrics)
                        .build()
                )
                .build()

            val wm = WorkManager.getInstance(context)
            // Return only after WorkManager has persisted the operation. Callers may clear saved
            // confirmation state after success, so acknowledging the queued operation early loses intent.
            wm.enqueueUniqueWork(uniqueWorkName, ExistingWorkPolicy.REPLACE, workRequest).result.get()
            Timber.tag("DownloadManager").d("Work enqueued: name=$uniqueWorkName, songs=${songs.size}")
        }
    }

    fun pauseSong(context: Context, songId: String) {
        kotlinx.coroutines.runBlocking {
            AppDatabase.getDatabase(context).downloadDao().updateStatus(songId, DownloadStatus.PAUSED)
        }
    }

    suspend fun resumeSong(
        context: Context,
        songId: String,
        playlistName: String,
        downloadPath: String = getDefaultDownloadPath()
    ) {
        val db = AppDatabase.getDatabase(context)
        val task = db.downloadDao().getBySongId(songId) ?: return
        db.downloadDao().updateStatus(songId, DownloadStatus.PENDING)
        enqueue(
            context = context,
            songs = listOf(
                SongDownloadInfo(
                    songId = task.songId,
                    url = task.url,
                    songTitle = task.songTitle,
                    songArtist = task.songArtist.split("/").map { it.trim() }.filter { it.isNotBlank() },
                    songAlbum = task.songAlbum,
                    songCover = task.songCover,
                    duration = 0,
                    fileType = task.fileType,
                )
            ),
            playlistName = playlistName,
            quality = DownloadQuality.entries.firstOrNull { it.name == task.requestedQuality }
                ?: defaultQuality(context),
            playlistId = "resume_${System.currentTimeMillis()}",
            downloadPath = downloadPath,
            saveSeparateLyrics = task.saveSeparateLyrics,
        )
    }

    fun deleteTask(context: Context, songId: String) {
        kotlinx.coroutines.runBlocking {
            AppDatabase.getDatabase(context).downloadDao().delete(songId)
        }
    }

    fun deleteAll(context: Context) {
        kotlinx.coroutines.runBlocking {
            AppDatabase.getDatabase(context).downloadDao().deleteAll()
        }
    }

    fun cancelAll(context: Context) {
        WorkManager.getInstance(context).cancelAllWorkByTag("download")
    }

    fun isSongDownloaded(songId: String): Boolean {
        val db = AppDatabase.getDatabase(AppContext.instance)
        val song = kotlinx.coroutines.runBlocking { db.songDao().getSong(songId).first() }
        val path = song?.path ?: return false
        if (path.startsWith("content://")) {
            return runCatching {
                AppContext.instance.contentResolver.openInputStream(path.toUri())?.use { true } ?: false
            }.getOrDefault(false)
        }
        return File(path).isFile
    }

    /** Existing app-library files can have their lyrics repaired without an audio URL. */
    suspend fun existingLocalSongIds(context: Context, songIds: Collection<String>): Set<String> =
        withContext(Dispatchers.IO) {
            if (songIds.isEmpty()) return@withContext emptySet()
            val wanted = songIds.toHashSet()
            AppDatabase.getDatabase(context).songDao().getLocalSongs().first()
                .asSequence()
                .filter { it.id in wanted }
                .filter { song ->
                    val path = song.path ?: return@filter false
                    if (path.startsWith("content://")) {
                        runCatching {
                            context.contentResolver.openInputStream(path.toUri())?.use { true } ?: false
                        }.getOrDefault(false)
                    } else {
                        File(path).isFile
                    }
                }
                .map { it.id }
                .toSet()
        }

    suspend fun isSongDownloading(songId: String): Boolean {
        val db = AppDatabase.getDatabase(AppContext.instance)
        val task = db.downloadDao().getBySongId(songId)
        return task?.status == DownloadStatus.DOWNLOADING || task?.status == DownloadStatus.PENDING
    }
}
