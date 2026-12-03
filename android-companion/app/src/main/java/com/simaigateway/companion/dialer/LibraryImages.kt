package com.simaigateway.companion.dialer

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import com.simaigateway.companion.dialer.filesystem.VfsContext
import com.simaigateway.companion.dialer.filesystem.VfsError
import com.simaigateway.companion.dialer.filesystem.VfsException
import com.simaigateway.companion.dialer.filesystem.VfsQuotas
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.math.roundToInt

internal object LibraryImages {
    private const val MAX_EDGE = 1536
    private const val MAX_PIXELS = 48_000_000L
    internal const val JPEG_MIME = "image/jpeg"

    fun normalize(resolver: ContentResolver, uri: Uri, ctx: VfsContext): ByteArray {
        resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0) && it.getLong(0) > VfsQuotas.LIBRARY_MAX_FILE_BYTES) tooLarge()
        }
        return normalize(ctx) {
            resolver.openInputStream(uri) ?: throw IOException("Image could not be opened.")
        }
    }

    fun normalizeCamera(jpeg: ByteArray, rotation: Int, ctx: VfsContext): ByteArray {
        if (jpeg.size > VfsQuotas.LIBRARY_MAX_FILE_BYTES) tooLarge()
        return normalize(ctx, rotation) { jpeg.inputStream() }
    }

    fun normalizeBytes(bytes: ByteArray, ctx: VfsContext): ByteArray {
        if (bytes.size > VfsQuotas.LIBRARY_MAX_FILE_BYTES) tooLarge()
        return normalize(ctx) { bytes.inputStream() }
    }

    /**
     * Validates a provider-generated image and preserves PNG/WebP format (including transparency)
     * when it already fits within Library dimension and byte limits; otherwise downscales cleanly.
     */
    fun normalizeGenerated(bytes: ByteArray, ctx: VfsContext): Pair<ByteArray, String> {
        if (bytes.size > VfsQuotas.LIBRARY_MAX_FILE_BYTES) tooLarge()
        ctx.checkNotCancelled()
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        val w = options.outWidth
        val h = options.outHeight
        val mime = options.outMimeType
        if (mime !in setOf(JPEG_MIME, "image/png", "image/webp") || w < 1 || h < 1) {
            throw VfsException(VfsError.UNSUPPORTED_FORMAT, "Provider returned an unsupported image format.")
        }
        if (w.toLong() * h > MAX_PIXELS) tooLarge()
        if (maxOf(w, h) <= MAX_EDGE && bytes.size <= VfsQuotas.LIBRARY_MAX_IMAGE_BYTES) {
            val ext = when (mime) {
                "image/png" -> "png"
                "image/webp" -> "webp"
                else -> "jpg"
            }
            return bytes to ext
        }
        return normalize(ctx) { bytes.inputStream() } to "jpg"
    }

    private fun normalize(ctx: VfsContext, rotation: Int? = null, source: () -> InputStream): ByteArray {
        fun open() = object : FilterInputStream(source()) {
            private var seen = 0L
            private fun count(bytes: Long) {
                if (bytes > 0) seen += bytes
                if (seen > VfsQuotas.LIBRARY_MAX_FILE_BYTES) tooLarge()
                ctx.checkNotCancelled()
            }

            override fun read(): Int = super.read().also { count(if (it < 0) 0 else 1) }
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int =
                super.read(bytes, offset, length).also { count(it.toLong()) }
            override fun skip(n: Long): Long = super.skip(n).also { count(it) }
        }

        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open().use { BitmapFactory.decodeStream(it, null, options) }
        val width = options.outWidth
        val height = options.outHeight
        if (options.outMimeType !in setOf(JPEG_MIME, "image/png", "image/webp") || width < 1 || height < 1) {
            throw VfsException(VfsError.UNSUPPORTED_FORMAT, "Choose a JPEG, PNG, or WebP image.")
        }
        if (width.toLong() * height > MAX_PIXELS) tooLarge()

        val orientation = if (rotation == null) open().use {
            val exif = try { ExifInterface(it) } catch (_: IOException) { null }
            exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } else null
        var sample = 1
        while (maxOf(width, height) / sample >= MAX_EDGE * 2) sample *= 2
        val bitmap = open().use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw VfsException(VfsError.UNSUPPORTED_FORMAT, "The image could not be decoded.")

        try {
            ctx.checkNotCancelled()
            val matrix = Matrix().apply {
                if (rotation != null) setRotate(rotation.toFloat())
                when (orientation) {
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                    ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                    ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
                    ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
                    ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                    ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
                    ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
                }
                val scale = (MAX_EDGE.toFloat() / maxOf(bitmap.width, bitmap.height)).coerceAtMost(1f)
                postScale(scale, scale)
            }
            val bounds = android.graphics.RectF(0f, 0f, bitmap.width.toFloat(), bitmap.height.toFloat())
            matrix.mapRect(bounds)
            matrix.postTranslate(-bounds.left, -bounds.top)
            val normalized = Bitmap.createBitmap(
                bounds.width().roundToInt().coerceAtLeast(1),
                bounds.height().roundToInt().coerceAtLeast(1),
                Bitmap.Config.ARGB_8888,
            )
            try {
                Canvas(normalized).apply {
                    drawColor(Color.WHITE)
                    drawBitmap(bitmap, matrix, android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
                }
                val out = ByteArrayOutputStream()
                for (quality in listOf(86, 75, 60, 45)) {
                    ctx.checkNotCancelled()
                    out.reset()
                    if (normalized.compress(Bitmap.CompressFormat.JPEG, quality, out) && out.size() <= VfsQuotas.LIBRARY_MAX_IMAGE_BYTES) {
                        return out.toByteArray()
                    }
                }
                tooLarge()
            } finally {
                normalized.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }

    fun forLive(jpeg: ByteArray): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        if (maxOf(bounds.outWidth, bounds.outHeight) <= 768) return jpeg

        val bitmap = BitmapFactory.decodeByteArray(
            jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = 2 },
        ) ?: throw VfsException(VfsError.UNSUPPORTED_FORMAT, "The image could not be prepared for Voice.")
        try {
            val output = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 85, output)) {
                throw VfsException(VfsError.UNSUPPORTED_FORMAT, "The image could not be prepared for Voice.")
            }
            return output.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun tooLarge(): Nothing =
        throw VfsException(VfsError.QUOTA_EXCEEDED, "This image exceeds the supported size limits.")
}
