package com.docstudio.core.print

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.docstudio.core.common.coroutines.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Result of saving an export to a user-visible location. */
data class SavedDownload(
    val displayName: String,
    val uri: Uri,
    /** Human readable location shown in a snackbar. */
    val locationLabel: String,
)

/**
 * Delivers export files to the rest of Android: the system share sheet via
 * [FileProvider] and "Save to Downloads" via MediaStore. Nothing is uploaded
 * anywhere by this class.
 */
@Singleton
class FileSharing @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    /**
     * Opens the share chooser for [files]. Returns false when none of the files
     * exist or no activity can handle the intent.
     */
    fun shareFiles(
        files: List<File>,
        mimeType: String,
        title: String,
        chooserTitle: String = "Share via",
    ): Boolean {
        val uris = files.filter { it.isFile }.mapNotNull { file ->
            runCatching { FileProvider.getUriForFile(context, authority(), file) }.getOrNull()
        }
        if (uris.isEmpty()) return false
        val sendIntent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = mimeType
                putExtra(Intent.EXTRA_STREAM, uris.first())
                putExtra(Intent.EXTRA_SUBJECT, title)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = mimeType
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                putExtra(Intent.EXTRA_SUBJECT, title)
            }
        }
        sendIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        sendIntent.clipData = ClipData.newUri(context.contentResolver, title, uris.first()).apply {
            uris.drop(1).forEach { uri -> addItem(ClipData.Item(uri)) }
        }
        val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    /**
     * Copies [file] into the public Downloads/DocStudio folder on Android 10+.
     * On older versions it falls back to the app-specific downloads folder
     * (no storage permission required). Returns null if the copy fails.
     */
    suspend fun saveToDownloads(file: File, displayName: String, mimeType: String): SavedDownload? =
        withContext(ioDispatcher) {
            if (!file.isFile) return@withContext null
            val safeName = displayName.substringAfterLast('/').substringAfterLast('\\').ifBlank { file.name }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveToMediaStore(file, safeName, mimeType)
            } else {
                saveToAppDownloads(file, safeName)
            }
        }

    private fun saveToMediaStore(file: File, displayName: String, mimeType: String): SavedDownload? {
        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/DocStudio")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
            } ?: throw IOException("Cannot open MediaStore output stream")
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            SavedDownload(displayName, uri, "Downloads/DocStudio/$displayName")
        } catch (_: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    private fun saveToAppDownloads(file: File, displayName: String): SavedDownload? {
        return try {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            val dir = File(base, "DocStudio").apply { mkdirs() }
            val target = File(dir, displayName)
            file.inputStream().use { input -> target.outputStream().use { output -> input.copyTo(output) } }
            SavedDownload(displayName, Uri.fromFile(target), target.absolutePath)
        } catch (_: Exception) {
            null
        }
    }

    private fun authority(): String = "${context.packageName}.fileprovider"
}
