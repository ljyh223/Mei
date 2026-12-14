package com.ljyh.mei.playback.source

import com.ljyh.mei.constants.DownloadQuality
import com.ljyh.mei.constants.MusicQuality

/**
 * One audio quality step. The chain decides which step to ask for, so providers no longer pick
 * their own fallback order: [rank] is the only comparable value.
 */
enum class QualityTier(val label: String, val rank: Int) {
    Low("标准", 0),
    High("高品质", 1),
    Lossless("无损", 2),
    HiRes("Hi-Res", 3),
    ;

    /** Quality name declared by LX scripts and by the catalog capability table. */
    val lxType: String
        get() = when (this) {
            Low -> "128k"
            High -> "320k"
            Lossless -> "flac"
            HiRes -> "flac24bit"
        }

    /** Official NetEase `level` value for this step. */
    val neteaseLevel: String
        get() = when (this) {
            Low -> "standard"
            High -> "exhigh"
            Lossless -> "lossless"
            HiRes -> "hires"
        }

    fun atLeast(other: QualityTier): Boolean = rank >= other.rank

    companion object {
        fun fromLx(type: String?): QualityTier? = when (type?.lowercase()) {
            "128k", "standard" -> Low
            "320k", "higher", "exhigh" -> High
            "flac", "lossless" -> Lossless
            "flac24bit", "hires", "hi-res", "jymaster", "jyeffect", "sky" -> HiRes
            else -> null
        }

        fun fromNetease(level: String?): QualityTier? = fromLx(level)

        fun fromMusicQuality(quality: MusicQuality): QualityTier = when (quality) {
            MusicQuality.STANDARD -> Low
            MusicQuality.EXHIGH -> High
            MusicQuality.LOSSLESS -> Lossless
            MusicQuality.HIRES,
            MusicQuality.JYEFFECT,
            MusicQuality.SKY,
            MusicQuality.JYMASTER,
            -> HiRes
        }

        /** A stored player quality string, as passed through `resolveMedia`. */
        fun fromRequested(quality: String?): QualityTier =
            fromLx(quality) ?: if (quality.isNullOrBlank()) High else HiRes

        fun fromDownloadQuality(quality: DownloadQuality): QualityTier = when (quality) {
            DownloadQuality.STANDARD -> Low
            DownloadQuality.EXHIGH -> High
            DownloadQuality.LOSSLESS -> Lossless
            DownloadQuality.JYMASTER,
            DownloadQuality.HIRES,
            -> HiRes
        }

        /** Descending, from [target] down to [floor] inclusive: the steps a request may accept. */
        fun descendingTo(target: QualityTier, floor: QualityTier = Low): List<QualityTier> =
            entries.filter { it.rank in floor.rank..target.rank }.sortedByDescending { it.rank }

        /**
         * Download walk: the selected step first, then down to [floor]. A selection already below
         * the floor keeps its own step instead of being raised.
         */
        fun downloadTiers(target: QualityTier, floor: QualityTier = High): List<QualityTier> {
            val bottom = if (target.rank < floor.rank) target else floor
            return descendingTo(target, bottom)
        }

        fun parse(name: String?): QualityTier? = entries.firstOrNull { it.name == name }
    }
}

/**
 * Unknown quality (a node that cannot state one, e.g. the unblock resolvers) counts as acceptable:
 * it must not be dropped, but [rank] comparison still lets a stated higher tier win.
 */
fun QualityTier?.meets(floor: QualityTier?): Boolean =
    this == null || floor == null || rank >= floor.rank
