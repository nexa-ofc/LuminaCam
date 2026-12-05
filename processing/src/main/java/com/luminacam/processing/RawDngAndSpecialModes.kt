package com.luminacam.processing

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min

object RawDngWriter {
    fun saveRawDngToMediaStore(
        context: Context,
        characteristics: CameraCharacteristics,
        captureResult: TotalCaptureResult,
        rawSensorImage: Image
    ): Uri? {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "RAW_${timestamp}.dng")
            put(MediaStore.Images.Media.MIME_TYPE, "image/x-adobe-dng")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/LuminaCam")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null

        return try {
            resolver.openOutputStream(uri)?.use { out ->
                DngCreator(characteristics, captureResult).use { dngCreator ->
                    dngCreator.writeImage(out, rawSensorImage)
                }
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            null
        }
    }
}

object DocumentAndPanoramaProcessor {

    fun rectifyDocument(source: Bitmap, srcQuadNormalized: FloatArray): Bitmap {
        require(srcQuadNormalized.size == 8) { "Membutuhkan 4 titik sudut [x0,y0..x3,y3]." }
        val w = source.width
        val h = source.height

        val srcPts = floatArrayOf(
            srcQuadNormalized[0] * w, srcQuadNormalized[1] * h,
            srcQuadNormalized[2] * w, srcQuadNormalized[3] * h,
            srcQuadNormalized[4] * w, srcQuadNormalized[5] * h,
            srcQuadNormalized[6] * w, srcQuadNormalized[7] * h
        )
        val outW = 1654
        val outH = 2339
        val dstPts = floatArrayOf(
            0f, 0f,
            outW.toFloat(), 0f,
            outW.toFloat(), outH.toFloat(),
            0f, outH.toFloat()
        )

        val matrix = Matrix().apply {
            setPolyToPoly(srcPts, 0, dstPts, 0, 4)
        }
        val warped = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(warped)
        canvas.drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG))

        val px = IntArray(outW * outH)
        warped.getPixels(px, 0, outW, 0, 0, outW, outH)
        for (i in px.indices) {
            val c = px[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val luma = (0.299f * r + 0.587f * g + 0.114f * b)
            val gain = when {
                luma > 185f -> 1.25f
                luma < 95f -> 0.72f
                else -> 1.0f
            }
            px[i] = Color.rgb(
                (r * gain).toInt().coerceIn(0, 255),
                (g * gain).toInt().coerceIn(0, 255),
                (b * gain).toInt().coerceIn(0, 255)
            )
        }
        warped.setPixels(px, 0, outW, 0, 0, outW, outH)
        return warped
    }

    fun stitchHorizontalPanorama(strips: List<Bitmap>): Bitmap {
        require(strips.isNotEmpty())
        if (strips.size == 1) return strips[0].copy(Bitmap.Config.ARGB_8888, false)

        val h = strips[0].height
        val stripW = strips[0].width
        val stepAdvance = (stripW * 0.45f).toInt().coerceAtLeast(32)
        val totalWidth = stripW + stepAdvance * (strips.size - 1)

        val result = Bitmap.createBitmap(totalWidth, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        strips.forEachIndexed { index, strip ->
            val offsetX = index * stepAdvance
            if (index == 0) {
                canvas.drawBitmap(strip, 0f, 0f, paint)
            } else {
                val overlapW = min(48, stripW / 3)
                val blended = strip.copy(Bitmap.Config.ARGB_8888, true)
                val row = IntArray(overlapW)
                for (y in 0 until h) {
                    blended.getPixels(row, 0, overlapW, 0, y, overlapW, 1)
                    for (x in 0 until overlapW) {
                        val alpha = ((x.toFloat() / overlapW) * 255f).toInt().coerceIn(0, 255)
                        row[x] = (row[x] and 0x00FFFFFF) or (alpha shl 24)
                    }
                    blended.setPixels(row, 0, overlapW, 0, y, overlapW, 1)
                }
                canvas.drawBitmap(blended, offsetX.toFloat(), 0f, paint)
                blended.recycle()
            }
        }
        return result
    }
}
