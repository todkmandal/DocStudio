package com.docstudio.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    private fun manifest(versionCode: Long, versionName: String = "0.3.0") = AppUpdateManifest(
        versionCode = versionCode,
        versionName = versionName,
        downloadUrl = "https://github.com/todkmandal/DocStudio/releases/latest",
        notes = "Bug fixes",
    )

    @Test
    fun newerVersionCodeIsReportedAsAvailable() {
        assertTrue(isNewerVersion(manifest(versionCode = 3), currentVersionCode = 2))
        assertTrue(isNewerVersion(manifest(versionCode = 100), currentVersionCode = 2))
    }

    @Test
    fun sameOrOlderVersionCodeIsNotAnUpdate() {
        assertFalse(isNewerVersion(manifest(versionCode = 2), currentVersionCode = 2))
        assertFalse(isNewerVersion(manifest(versionCode = 1), currentVersionCode = 2))
        assertFalse(isNewerVersion(manifest(versionCode = 0), currentVersionCode = 0))
    }

    @Test
    fun manifestCarriesDownloadUrlAndNotes() {
        val update = manifest(versionCode = 5, versionName = "0.5.0")
        assertEquals("0.5.0", update.versionName)
        assertEquals("https://github.com/todkmandal/DocStudio/releases/latest", update.downloadUrl)
        assertEquals("Bug fixes", update.notes)
    }
}
