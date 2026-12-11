package com.ljyh.mei.playback.source

import com.ljyh.mei.constants.DownloadQuality
import com.ljyh.mei.constants.MusicQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityTierTest {

    @Test fun lxAndOfficialNamesMapToTheSameSteps() {
        assertEquals(QualityTier.Low, QualityTier.fromLx("128k"))
        assertEquals(QualityTier.High, QualityTier.fromLx("320k"))
        assertEquals(QualityTier.Lossless, QualityTier.fromLx("flac"))
        assertEquals(QualityTier.HiRes, QualityTier.fromLx("flac24bit"))
        assertEquals(QualityTier.High, QualityTier.fromNetease("exhigh"))
        assertEquals(QualityTier.Lossless, QualityTier.fromNetease("lossless"))
        assertEquals(QualityTier.HiRes, QualityTier.fromNetease("jymaster"))
        assertNull(QualityTier.fromLx("unknown"))
    }

    @Test fun acceptedStepsAreDescendingAndStopAtTheFloor() {
        assertEquals(
            listOf(QualityTier.Lossless, QualityTier.High, QualityTier.Low),
            QualityTier.descendingTo(QualityTier.Lossless),
        )
        assertEquals(
            listOf(QualityTier.High),
            QualityTier.descendingTo(QualityTier.High, floor = QualityTier.High),
        )
    }

    @Test fun playerAndDownloadQualitiesMapToSteps() {
        assertEquals(QualityTier.Low, QualityTier.fromMusicQuality(MusicQuality.STANDARD))
        assertEquals(QualityTier.High, QualityTier.fromMusicQuality(MusicQuality.EXHIGH))
        assertEquals(QualityTier.Lossless, QualityTier.fromMusicQuality(MusicQuality.LOSSLESS))
        assertEquals(QualityTier.HiRes, QualityTier.fromMusicQuality(MusicQuality.HIRES))
        assertEquals(QualityTier.HiRes, QualityTier.fromDownloadQuality(DownloadQuality.JYMASTER))
    }

    @Test fun anUnknownTierStillSatisfiesTheFloor() {
        val unknown: QualityTier? = null
        assertTrue(unknown.meets(QualityTier.HiRes))
        assertTrue(QualityTier.High.meets(QualityTier.High))
        assertTrue(!QualityTier.Low.meets(QualityTier.High))
    }

    @Test fun decodedFormatDecidesTheTier() {
        // A 128 kbit/s MP3 served for a lossless request must never read as lossless.
        assertEquals(QualityTier.Low, AudioFormatTier.of("audio/mpeg", 44_100, 128_000))
        assertEquals(QualityTier.High, AudioFormatTier.of("audio/mpeg", 44_100, 320_000))
        assertEquals(QualityTier.Lossless, AudioFormatTier.of("audio/flac", 44_100, 900_000))
        assertEquals(QualityTier.HiRes, AudioFormatTier.of("audio/flac", 96_000, 2_800_000))
        assertEquals(QualityTier.HiRes, AudioFormatTier.of("audio/x-flac", 192_000, 0))
        assertNull(AudioFormatTier.of("video/mp4", 44_100, 128_000))
        assertNull(AudioFormatTier.of(null, null, null))
    }
}
