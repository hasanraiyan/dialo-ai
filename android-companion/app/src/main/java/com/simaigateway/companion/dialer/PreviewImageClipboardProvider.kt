package com.simaigateway.companion.dialer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.FileNotFoundException
import java.util.UUID

/** Exposes only the currently copied JPEG through Android's temporary clipboard URI grant. */
class PreviewImageClipboardProvider : ContentProvider() {
    private data class Image(val id: String, val name: String, val bytes: ByteArray)

    companion object {
        private const val MIME_TYPE = "image/jpeg"
        @Volatile private var currentImage: Image? = null

        internal fun copy(context: Context, filename: String, jpeg: ByteArray) {
            val image = Image(UUID.randomUUID().toString(), filename, jpeg)
            val uri = Uri.Builder().scheme("content")
                .authority("${context.packageName}.preview-clipboard").appendPath(image.id).build()
            currentImage = image
            val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
            clipboard.setPrimaryClip(ClipData(filename, arrayOf(MIME_TYPE), ClipData.Item(uri)))
        }
    }

    private fun find(uri: Uri): Image? =
        currentImage?.takeIf { uri.pathSegments.singleOrNull() == it.id }

    override fun onCreate() = true

    override fun getType(uri: Uri): String? = find(uri)?.let { MIME_TYPE }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor {
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns).apply {
            find(uri)?.let { image ->
                addRow(columns.map { column ->
                    when (column) {
                        OpenableColumns.DISPLAY_NAME -> image.name
                        OpenableColumns.SIZE -> image.bytes.size
                        else -> null
                    }
                })
            }
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException()
        val image = find(uri) ?: throw FileNotFoundException()
        return openPipeHelper(uri, MIME_TYPE, null, image.bytes) { output, _, _, _, _ ->
            ParcelFileDescriptor.AutoCloseOutputStream(output).use { it.write(image.bytes) }
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}
