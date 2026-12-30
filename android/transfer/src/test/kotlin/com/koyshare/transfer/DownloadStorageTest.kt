package com.koyshare.transfer

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class DownloadStorageTest {
    @Test
    fun splitSafeRelativePathHandlesSingleAndNestedFiles() {
        val (dirs1, name1) = DownloadStorage.splitSafeRelativePath("photo.jpg")
        assertEquals(emptyList<String>(), dirs1)
        assertEquals("photo.jpg", name1)

        val (dirs2, name2) = DownloadStorage.splitSafeRelativePath("project/assets/logo.png")
        assertEquals(listOf("project", "assets"), dirs2)
        assertEquals("logo.png", name2)

        try {
            DownloadStorage.splitSafeRelativePath("../etc/passwd")
            fail("Expected SecurityException for path traversal")
        } catch (_: SecurityException) {
            // Expected
        }
    }

    @Test
    fun normalizeMimeTypeHandlesWildcardsAndKnownExtensions() {
        assertEquals("application/vnd.android.package-archive", DownloadStorage.normalizeMimeType("*/*", "app.apk"))
        assertEquals("application/pdf", DownloadStorage.normalizeMimeType("", "report.pdf"))
        assertEquals("image/jpeg", DownloadStorage.normalizeMimeType("application/octet-stream", "pic.JPG"))
        assertEquals("image/png", DownloadStorage.normalizeMimeType("image/png", "pic.png"))
        assertEquals("application/octet-stream", DownloadStorage.normalizeMimeType("*/*", "archive.unknownext"))
    }
}
