package com.foldmedia.app.engine

import com.foldmedia.app.model.VideoSubtitleRemoveMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YtDlpEngineTest {

    @Test
    fun buildsBoundedSubtitleRemovalFiltersAcrossOrientations() {
        assertNull(YtDlpEngine.buildSubtitleRemovalFilter(1080, 1920, VideoSubtitleRemoveMode.OFF))
        assertNull(YtDlpEngine.buildSubtitleRemovalFilter(1080, 1920, VideoSubtitleRemoveMode.SOFT_STRIP))
        assertNull(YtDlpEngine.buildSubtitleRemovalFilter(32, 32, VideoSubtitleRemoveMode.DELOGO_BOTTOM))

        val portraitDelogo = YtDlpEngine.buildSubtitleRemovalFilter(1080, 1920, VideoSubtitleRemoveMode.DELOGO_BOTTOM)
        assertNotNull(portraitDelogo)
        assertTrue(portraitDelogo!!.startsWith("delogo="))

        val landscape4kDelogo = YtDlpEngine.buildSubtitleRemovalFilter(3840, 2160, VideoSubtitleRemoveMode.DELOGO_BOTTOM)
        assertEquals("delogo=x=307:y=1856:w=3226:h=302", landscape4kDelogo)

        val compactDelogo = YtDlpEngine.buildSubtitleRemovalFilter(1000, 1000, VideoSubtitleRemoveMode.DELOGO_BOTTOM, bandRatio = 0.10f)
        assertEquals("delogo=x=80:y=898:w=840:h=100", compactDelogo)

        val oddHeightCrop = YtDlpEngine.buildSubtitleRemovalFilter(720, 1281, VideoSubtitleRemoveMode.CROP_BOTTOM, bandRatio = 0.14f)
        assertEquals("crop=iw:1100:0:0", oddHeightCrop)

        val tallCrop = YtDlpEngine.buildSubtitleRemovalFilter(1080, 1000, VideoSubtitleRemoveMode.CROP_BOTTOM, bandRatio = 0.20f)
        assertEquals("crop=iw:800:0:0", tallCrop)
    }
}
