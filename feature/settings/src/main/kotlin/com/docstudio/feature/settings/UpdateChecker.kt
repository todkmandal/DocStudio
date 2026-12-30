package com.docstudio.feature.settings

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Update manifest served by the DocStudio site / relay: `/app/version.json`. */
data class AppUpdateManifest(
    val versionCode: Long,
    val versionName: String,
    val downloadUrl: String,
    val notes: String,
)

/** Result shown in Settings for the automatic update check. */
sealed interface UpdateCheckState {
    data object Checking : UpdateCheckState
    data object NoSource : UpdateCheckState
    data class UpToDate(val latestVersionName: String) : UpdateCheckState
    data class Available(val update: AppUpdateManifest) : UpdateCheckState
    data class Failed(val message: String) : UpdateCheckState
}

/**
 * Fetches and parses `version.json`:
 * `{"versionCode": 3, "versionName": "0.3.0", "downloadUrl": "https://…", "notes": "…"}`.
 * Throws IOException/IllegalArgumentException so the caller can show a friendly
 * error and keep the app usable offline.
 */
internal fun fetchAppUpdateManifest(urlText: String): AppUpdateManifest {
    val url = URL(urlText.trim())
    val connection = (url.openConnection() as? HttpURLConnection)
        ?: throw IOException("Unsupported update URL")
    try {
        connection.requestMethod = "GET"
        connection.connectTimeout = 5_000
        connection.readTimeout = 8_000
        connection.instanceFollowRedirects = true
        connection.useCaches = false
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", "DocStudio-Android")
        val status = connection.responseCode
        if (status !in 200..299) throw IOException("Update server returned HTTP $status")
        val body = connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        if (body.length > 64 * 1024) throw IOException("Update manifest is too large")
        val json = JSONObject(body)
        val versionCode = json.optLong("versionCode", 0L)
        val versionName = json.optString("versionName", "").trim().ifBlank {
            json.optString("version", "").trim()
        }
        val downloadUrl = json.optString("downloadUrl", "").trim().ifBlank {
            json.optString("url", "").trim()
        }
        val notes = json.optString("notes", "").trim().ifBlank {
            json.optString("changelog", "").trim()
        }
        if (versionCode <= 0L || versionName.isBlank()) {
            throw IOException("Update manifest is missing versionCode/versionName")
        }
        return AppUpdateManifest(
            versionCode = versionCode,
            versionName = versionName,
            downloadUrl = downloadUrl,
            notes = notes,
        )
    } finally {
        connection.disconnect()
    }
}

/** True when the manifest describes a strictly newer build than [currentVersionCode]. */
internal fun isNewerVersion(manifest: AppUpdateManifest, currentVersionCode: Long): Boolean =
    manifest.versionCode > currentVersionCode
