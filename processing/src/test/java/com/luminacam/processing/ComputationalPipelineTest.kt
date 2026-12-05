package com.luminacam.processing

import android.graphics.Bitmap
import android.graphics.Color
import com.luminacam.camera.MotionPhotoMuxer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
class ComputationalPipelineTest {

    @Test
    fun motionPhotoMuxer_embedsValidXmpAndMp4Offset() {
        val dummyBmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.DKGRAY)
        }
        val jpegBytes = ByteArrayOutputStream().use {
            dummyBmp.compress(Bitmap.CompressFormat.JPEG, 90, it)
            it.toByteArray()
        }

        val fakeMp4 = File.createTempFile("test_motion", ".mp4").apply {
            writeBytes(ByteArray(4096) { 0x42 })
            deleteOnExit()
        }

        val muxedBytes = MotionPhotoMuxer.buildMotionPhotoBytes(jpegBytes, fakeMp4, 1_500_000L)
        val outFile = File.createTempFile("final_motion", ".jpg").apply {
            writeBytes(muxedBytes)
            deleteOnExit()
        }

        val extracted = MotionPhotoMuxer.extractEmbeddedVideoOffset(outFile)
        assertNotNull("Offset video MP4 tertanam harus terbaca dari XMP", extracted)
        assertEquals(4096L, extracted!!.second)
        assertEquals(outFile.length() - 4096L, extracted.first)
    }

    @Test
    fun moonDetector_detectsBrightLunarDiskOnDarkSky() {
        val frame = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(8, 10, 18))
            for (y in 82..118) {
                for (x in 82..118) {
                    val dx = x - 100
                    val dy = y - 100
                    if (dx * dx + dy * dy <= 18 * 18) {
                        setPixel(x, y, Color.rgb(240, 238, 230))
                    }
                }
            }
        }

        val processor = MoonAstroProcessor()
        val result = processor.detectLunarDisk(frame)
        assertTrue("Piringan bulan harus terdeteksi otomatis", result.detected)
        assertTrue(result.confidence > 0.6f)
    }
}
