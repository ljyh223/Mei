package com.ljyh.mei.playback.source

/**
 * Reads the tier of the stream that is actually decoded, not the tier a source claimed.
 *
 * Media3 exposes the decoded format once the extractor has parsed the file, which is the only
 * signal the app can trust: scripts routinely announce `flac` for a 128 kbit/s MP3 and the official
 * API reports the requested level even when it serves a preview or a lower step.
 */
object AudioFormatTier {

    private const val HIGH_BITRATE = 192_000
    private const val FLAC_HI_RES_RATE = 48_000
    private const val FLAC_HI_RES_BITRATE = 1_400_000

    fun of(mimeType: String?, sampleRate: Int?, bitrate: Int?): QualityTier? {
        val mime = mimeType?.lowercase() ?: return null
        val rate = sampleRate ?: 0
        val bitRate = bitrate ?: 0
        return when {
            mime.contains("flac") || mime.contains("alac") || mime.contains("x-flac") ->
                if (rate > FLAC_HI_RES_RATE || bitRate >= FLAC_HI_RES_BITRATE) QualityTier.HiRes
                else QualityTier.Lossless

            mime.contains("mpeg") || mime.contains("mp3") ||
                mime.contains("aac") || mime.contains("mp4a") || mime.contains("opus") ->
                // A lossy stream cannot be lossless, whatever the label says.
                if (bitRate >= HIGH_BITRATE) QualityTier.High else QualityTier.Low

            mime.contains("wav") || mime.contains("raw") ->
                if (rate > FLAC_HI_RES_RATE) QualityTier.HiRes else QualityTier.Lossless

            else -> null
        }
    }
}
