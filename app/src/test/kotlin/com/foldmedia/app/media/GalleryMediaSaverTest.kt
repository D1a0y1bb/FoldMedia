package com.foldmedia.app.media

import org.junit.Assert.assertEquals
import org.junit.Test

class GalleryMediaSaverTest {

    @Test
    fun detectsHeicAvifAndCommonFormatsFromMagicBytes() {
        val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00)
        assertEquals("jpg" to "image/jpeg", GalleryMediaSaver.detectImageType(jpegBytes, null))

        val pngBytes = byteArrayOf(
            0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(),
            0x0D, 0x0A, 0x1A, 0x0A
        )
        assertEquals("png" to "image/png", GalleryMediaSaver.detectImageType(pngBytes, null))

        val gifBytes = "GIF89a...".toByteArray(Charsets.US_ASCII)
        assertEquals("gif" to "image/gif", GalleryMediaSaver.detectImageType(gifBytes, null))

        val webpBytes = "RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray(Charsets.US_ASCII)
        assertEquals("webp" to "image/webp", GalleryMediaSaver.detectImageType(webpBytes, null))

        val heicDirect = byteArrayOf(0, 0, 0, 24) + "ftypheic\u0000\u0000\u0000\u0000mif1heic".toByteArray(Charsets.US_ASCII)
        assertEquals("heic" to "image/heic", GalleryMediaSaver.detectImageType(heicDirect, "jpg"))

        val mif1CompatHeic = byteArrayOf(0, 0, 0, 24) + "ftypmif1\u0000\u0000\u0000\u0000heix".toByteArray(Charsets.US_ASCII)
        assertEquals("heic" to "image/heic", GalleryMediaSaver.detectImageType(mif1CompatHeic, null))

        val avifBytes = byteArrayOf(0, 0, 0, 20) + "ftypavif\u0000\u0000\u0000\u0000avif".toByteArray(Charsets.US_ASCII)
        assertEquals("avif" to "image/avif", GalleryMediaSaver.detectImageType(avifBytes, "jpg"))

        assertEquals("heic" to "image/heic", GalleryMediaSaver.detectImageType(byteArrayOf(1, 2, 3), "heic"))
        assertEquals("avif" to "image/avif", GalleryMediaSaver.detectImageType(byteArrayOf(1, 2, 3), "avif"))
    }
}
