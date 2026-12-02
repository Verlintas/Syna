package com.syna.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoViewerTest {
    private val fixedNow = 1_767_225_600_000L // 2026-01-01T00:00:00Z

    @Test
    fun fallbackNameUsesUtcTimestampAndMimeExtension() {
        assertEquals(
            "syna-image-20260101-000000.jpg",
            defaultPhotoFileName(name = null, mime = "image/jpeg", nowMs = fixedNow),
        )
    }

    @Test
    fun attachmentNameKeepsItsImageExtension() {
        assertEquals(
            "vacation.jpg",
            defaultPhotoFileName("vacation.JPG", "image/jpeg", fixedNow),
        )
        assertEquals(
            "scan.jpeg",
            defaultPhotoFileName("scan.jpeg", "image/jpeg", fixedNow),
        )
    }

    @Test
    fun nameWithoutExtensionUsesMimeType() {
        assertEquals(
            "my photo.png",
            defaultPhotoFileName("my photo", "image/png", fixedNow),
        )
        assertEquals(
            "animation.webp",
            defaultPhotoFileName("animation", "image/webp; charset=binary", fixedNow),
        )
    }

    @Test
    fun unknownMimeFallsBackToPng() {
        assertEquals(
            "photo.png",
            defaultPhotoFileName("photo", "", fixedNow),
        )
        assertEquals(
            "syna-image-20260101-000000.png",
            defaultPhotoFileName(null, "application/octet-stream", fixedNow),
        )
    }

    @Test
    fun pathTraversalAndUnsafeCharactersAreRemoved() {
        assertEquals(
            "private_.png",
            defaultPhotoFileName("..\\secret/../private?.png", "image/png", fixedNow),
        )
        assertEquals(
            "weird_name_.jpg",
            defaultPhotoFileName("weird:name*.jpg", "image/jpeg", fixedNow),
        )
    }

    @Test
    fun emptyOrDotOnlyNamesUseTheFallback() {
        assertEquals(
            "syna-image-20260101-000000.png",
            defaultPhotoFileName("   ", "image/png", fixedNow),
        )
        assertEquals(
            "syna-image-20260101-000000.png",
            defaultPhotoFileName("...", null, fixedNow),
        )
    }

    @Test
    fun veryLongNamesAreTruncated() {
        val name = defaultPhotoFileName("a".repeat(400) + ".png", "image/png", fixedNow)
        assertEquals(84, name.length)
        assertTrue(name.endsWith(".png"))
    }

    @Test
    fun fitSizeMatchesContentScaleFit() {
        val portrait = photoFitWithin(1000f, 2000f, 400f, 800f)
        assertEquals(400f, portrait.width, 0.001f)
        assertEquals(800f, portrait.height, 0.001f)

        val landscape = photoFitWithin(2000f, 1000f, 400f, 800f)
        assertEquals(400f, landscape.width, 0.001f)
        assertEquals(200f, landscape.height, 0.001f)
    }

    @Test
    fun panLimitStopsAtImageEdges() {
        // 1000x2000 fitted into 400x800 gives a 400x800 base image.
        assertEquals(200f, photoPanLimit(400f, 400f, 2f), 0.001f)
        assertEquals(400f, photoPanLimit(800f, 800f, 2f), 0.001f)
        assertEquals(0f, photoPanLimit(400f, 400f, 1f), 0.001f)
        // The fitted image is narrower than the viewport, so it cannot pan sideways.
        assertEquals(0f, photoPanLimit(200f, 400f, 2f), 0.001f)
    }
}
