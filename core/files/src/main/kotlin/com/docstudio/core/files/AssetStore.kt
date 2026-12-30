package com.docstudio.core.files

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.docstudio.core.common.coroutines.IoDispatcher
import com.docstudio.core.common.hashing.Sha256
import com.docstudio.core.model.newDocumentId
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Metadata of a file copied into a project's private storage. */
data class StoredAsset(
    val sha256: String,
    val sizeBytes: Long,
    val fileName: String,
    val mimeType: String?,
    /** Path relative to the project directory, e.g. `assets/<uuid>-photo.jpg`. */
    val relativePath: String,
)

/** Imports user files into project storage, preserving the original bytes. */
interface AssetStore {
    suspend fun importFromUri(projectId: String, uri: Uri): StoredAsset
    suspend fun storeBytes(
        projectId: String,
        bytes: ByteArray,
        fileName: String,
        mimeType: String? = null,
    ): StoredAsset

    suspend fun storeStream(
        projectId: String,
        input: InputStream,
        fileName: String,
        mimeType: String? = null,
    ): StoredAsset

    /** Saves [bytes] as the project's thumbnail and returns its relative path. */
    suspend fun saveThumbnail(projectId: String, bytes: ByteArray): String

    fun thumbnailFile(projectId: String): File
    fun assetFile(projectId: String, relativePath: String): File
}

@Singleton
class LocalAssetStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val files: ProjectFiles,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : AssetStore {

    override suspend fun importFromUri(projectId: String, uri: Uri): StoredAsset =
        withContext(ioDispatcher) {
            val resolver = context.contentResolver
            val mimeType = resolver.getType(uri)
            val displayName = queryDisplayName(resolver, uri)
                ?: ("imported-${System.currentTimeMillis()}${extensionForMime(mimeType)}")
            val input = resolver.openInputStream(uri)
                ?: throw IOException("Unable to open input stream for $uri")
            input.use { storeStreamInternal(projectId, it, displayName, mimeType) }
        }

    override suspend fun storeBytes(
        projectId: String,
        bytes: ByteArray,
        fileName: String,
        mimeType: String?,
    ): StoredAsset = withContext(ioDispatcher) {
        ByteArrayInputStream(bytes).use { storeStreamInternal(projectId, it, fileName, mimeType) }
    }

    override suspend fun storeStream(
        projectId: String,
        input: InputStream,
        fileName: String,
        mimeType: String?,
    ): StoredAsset = withContext(ioDispatcher) {
        storeStreamInternal(projectId, input, fileName, mimeType)
    }

    override suspend fun saveThumbnail(projectId: String, bytes: ByteArray): String =
        withContext(ioDispatcher) {
            writeAtomically(files.thumbnailFile(projectId), bytes)
            THUMBNAIL_FILE_NAME
        }

    override fun thumbnailFile(projectId: String): File = files.thumbnailFile(projectId)

    override fun assetFile(projectId: String, relativePath: String): File =
        files.resolveAsset(projectId, relativePath)

    private fun storeStreamInternal(
        projectId: String,
        input: InputStream,
        fileName: String,
        mimeType: String?,
    ): StoredAsset {
        val assetsDir = files.assetsDir(projectId)
        if (!assetsDir.exists() && !assetsDir.mkdirs()) {
            throw IOException("Cannot create assets directory: $assetsDir")
        }
        val safeName = sanitizeFileName(fileName)
        val storedName = "${newDocumentId()}-$safeName"
        val target = File(assetsDir, storedName)
        val temp = File(assetsDir, "$storedName.part")
        try {
            FileOutputStream(temp).use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    if (read > 0) output.write(buffer, 0, read)
                }
            }
            if (!temp.renameTo(target)) {
                throw IOException("Cannot move imported file into place: $target")
            }
        } catch (t: Throwable) {
            temp.delete()
            target.delete()
            throw t
        }
        val checksum = target.inputStream().use { Sha256.hex(it) }
        return StoredAsset(
            sha256 = checksum,
            sizeBytes = target.length(),
            fileName = safeName,
            mimeType = mimeType,
            relativePath = "$ASSETS_DIR_NAME/$storedName",
        )
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: throw IOException("No parent directory for $target")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("Cannot create directory: $parent")
        }
        val temp = File(parent, "${target.name}.part")
        try {
            FileOutputStream(temp).use { it.write(bytes) }
            if (!temp.renameTo(target)) {
                target.delete()
                if (!temp.renameTo(target)) {
                    throw IOException("Cannot move file into place: $target")
                }
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? =
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (!cursor.moveToFirst()) return@use null
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                }
        }.getOrNull()
}

/** Keeps imported file names readable while preventing path traversal. */
internal fun sanitizeFileName(raw: String): String {
    val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
    val cleaned = base
        .map { ch -> if (ch.isLetterOrDigit() || ch == '.' || ch == '_' || ch == '-' || ch == ' ') ch else '_' }
        .joinToString("")
        .trim('.', ' ')
        .take(80)
    return cleaned.ifBlank { "file" }
}

private fun extensionForMime(mime: String?): String = when (mime?.lowercase()) {
    "image/jpeg" -> ".jpg"
    "image/png" -> ".png"
    "image/webp" -> ".webp"
    "image/heic", "image/heif" -> ".heic"
    "application/pdf" -> ".pdf"
    "text/plain" -> ".txt"
    else -> ""
}
