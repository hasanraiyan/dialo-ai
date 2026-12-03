package com.simaigateway.companion.dialer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.simaigateway.companion.dialer.filesystem.VfsContext
import com.simaigateway.companion.dialer.filesystem.VfsQuotas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class LibraryImageProcessingTest {
    @Test
    fun normalizesOrientationAndStripsLocationFromChatAndLiveImages() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("library-fixture", ".jpg", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(3200, 800, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.BLUE)
                source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            } finally {
                bitmap.recycle()
            }
            ExifInterface(source.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                setAttribute(ExifInterface.TAG_GPS_LATITUDE, "20/1,0/1,0/1")
                setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
                setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "75/1,0/1,0/1")
                setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "E")
                saveAttributes()
            }
            assertTrue(ExifInterface(source.absolutePath).hasAttribute(ExifInterface.TAG_GPS_LATITUDE))

            val chat = LibraryImages.normalize(context.contentResolver, Uri.fromFile(source), VfsContext(isUiActor = true))
            val camera = LibraryImages.normalizeCamera(source.readBytes(), 90, VfsContext(isUiActor = true))
            val live = LibraryImages.forLive(chat)
            assertTrue(chat.size <= VfsQuotas.LIBRARY_MAX_IMAGE_BYTES)
            assertEquals(384 to 1536, dimensions(chat))
            assertEquals(384 to 1536, dimensions(camera))
            assertFalse(ExifInterface(camera.inputStream()).hasAttribute(ExifInterface.TAG_GPS_LATITUDE))
            assertEquals(192 to 768, dimensions(live))
            assertFalse(ExifInterface(chat.inputStream()).hasAttribute(ExifInterface.TAG_GPS_LATITUDE))
            assertFalse(ExifInterface(live.inputStream()).hasAttribute(ExifInterface.TAG_GPS_LATITUDE))
        } finally {
            source.delete()
        }
    }

    private fun dimensions(jpeg: ByteArray): Pair<Int, Int> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        return bounds.outWidth to bounds.outHeight
    }
}
