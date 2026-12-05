package com.luminacam.processing

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class MoonDetectionResult(
    val detected: Boolean,
    val boundingBoxNormalized: RectF?,
    val confidence: Float,
    val recommendedExposureTimeNs: Long = 2_000_000L,
    val recommendedIso: Int = 100
)

class MoonAstroProcessor {

    fun detectLunarDisk(lumaFrame: Bitmap): MoonDetectionResult {
        val w = lumaFrame.width
        val h = lumaFrame.height
        val pixels = IntArray(w * h)
        lumaFrame.getPixels(pixels, 0, w, 0, 0, w, h)

        var brightCount = 0
        var minX = w
        var minY = h
        var maxX = 0
        var maxY = 0
        var darkBackgroundCount = 0

        for (y in 0 until h step 2) {
            for (x in 0 until w step 2) {
                val c = pixels[y * w + x]
                val yVal = ((c shr 16) and 0xFF) * 0.299f + ((c shr 8) and 0xFF) * 0.587f + (c and 0xFF) * 0.114f
                if (yVal > 205f) {
                    brightCount++
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                } else if (yVal < 42f) {
                    darkBackgroundCount++
                }
            }
        }

        val sampledTotal = (w / 2) * (h / 2)
        val darkRatio = darkBackgroundCount.toFloat() / max(sampledTotal, 1)
        if (brightCount < 16 || darkRatio < 0.55f) {
            return MoonDetectionResult(false, null, 0f)
        }

        val boxW = (maxX - minX).coerceAtLeast(1)
        val boxH = (maxY - minY).coerceAtLeast(1)
        val aspectRatio = min(boxW, boxH).toFloat() / max(boxW, boxH).toFloat()
        val areaFraction = (boxW * boxH).toFloat() / (w * h).toFloat()
        val isMoonCandidate = aspectRatio >= 0.45f && areaFraction in 0.0005f..0.35f

        val confidence = if (isMoonCandidate) (aspectRatio * darkRatio).coerceIn(0f, 1f) else 0f
        return MoonDetectionResult(
            detected = confidence >= 0.52f,
            boundingBoxNormalized = if (confidence >= 0.52f) {
                RectF(
                    minX.toFloat() / w,
                    minY.toFloat() / h,
                    maxX.toFloat() / w,
                    maxY.toFloat() / h
                )
            } else null,
            confidence = confidence
        )
    }

    fun stackAndDeconvolveMoonFrames(frames: List<Bitmap>, iterations: Int = 6): Bitmap {
        require(frames.isNotEmpty())
        val w = frames[0].width
        val h = frames[0].height
        val accumR = FloatArray(w * h)
        val accumG = FloatArray(w * h)
        val accumB = FloatArray(w * h)
        var totalWeight = 0f

        val refCentroid = computeBrightCentroid(frames[0])

        for (frame in frames) {
            val centroid = computeBrightCentroid(frame)
            val dx = (refCentroid.first - centroid.first).roundToInt()
            val dy = (refCentroid.second - centroid.second).roundToInt()

            val px = IntArray(w * h)
            frame.getPixels(px, 0, w, 0, 0, w, h)

            val weight = computeContrastWeight(px, w, h)
            totalWeight += weight

            for (y in 0 until h) {
                val sy = (y - dy).coerceIn(0, h - 1)
                for (x in 0 until w) {
                    val sx = (x - dx).coerceIn(0, w - 1)
                    val c = px[sy * w + sx]
                    val idx = y * w + x
                    accumR[idx] += ((c shr 16) and 0xFF) * weight
                    accumG[idx] += ((c shr 8) and 0xFF) * weight
                    accumB[idx] += (c and 0xFF) * weight
                }
            }
        }

        val invW = 1f / max(totalWeight, 1e-4f)
        val stackedR = FloatArray(w * h) { (accumR[it] * invW / 255f).coerceIn(1e-4f, 1f) }
        val stackedG = FloatArray(w * h) { (accumG[it] * invW / 255f).coerceIn(1e-4f, 1f) }
        val stackedB = FloatArray(w * h) { (accumB[it] * invW / 255f).coerceIn(1e-4f, 1f) }

        val deconvR = richardsonLucyChannel(stackedR, w, h, iterations)
        val deconvG = richardsonLucyChannel(stackedG, w, h, iterations)
        val deconvB = richardsonLucyChannel(stackedB, w, h, iterations)

        val out = IntArray(w * h)
        for (i in out.indices) {
            out[i] = Color.rgb(
                (deconvR[i] * 255f).roundToInt().coerceIn(0, 255),
                (deconvG[i] * 255f).roundToInt().coerceIn(0, 255),
                (deconvB[i] * 255f).roundToInt().coerceIn(0, 255)
            )
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun richardsonLucyChannel(observed: FloatArray, w: Int, h: Int, iterations: Int): FloatArray {
        var estimate = observed.copyOf()
        val kernel = floatArrayOf(
            0.0625f, 0.125f, 0.0625f,
            0.125f,  0.25f,  0.125f,
            0.0625f, 0.125f, 0.0625f
        )

        repeat(iterations) {
            val blurred = convolve3x3(estimate, w, h, kernel)
            val ratio = FloatArray(w * h) { i -> observed[i] / max(blurred[i], 1e-4f) }
            val correction = convolve3x3(ratio, w, h, kernel)
            for (i in estimate.indices) {
                estimate[i] = (estimate[i] * correction[i]).coerceIn(0f, 1f)
            }
        }
        return estimate
    }

    private fun convolve3x3(src: FloatArray, w: Int, h: Int, k: FloatArray): FloatArray {
        val dst = FloatArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0f
                var ki = 0
                for (dy in -1..1) {
                    val sy = (y + dy).coerceIn(0, h - 1)
                    for (dx in -1..1) {
                        val sx = (x + dx).coerceIn(0, w - 1)
                        sum += src[sy * w + sx] * k[ki++]
                    }
                }
                dst[y * w + x] = sum
            }
        }
        return dst
    }

    private fun computeBrightCentroid(bmp: Bitmap): Pair<Float, Float> {
        var sumX = 0.0
        var sumY = 0.0
        var sumMass = 0.0
        for (y in 0 until bmp.height step 2) {
            for (x in 0 until bmp.width step 2) {
                val luma = ((bmp.getPixel(x, y) shr 8) and 0xFF).toDouble()
                if (luma > 80.0) {
                    val m = luma * luma
                    sumX += x * m
                    sumY += y * m
                    sumMass += m
                }
            }
        }
        return if (sumMass > 0.0) (sumX / sumMass).toFloat() to (sumY / sumMass).toFloat()
        else (bmp.width / 2f) to (bmp.height / 2f)
    }

    private fun computeContrastWeight(px: IntArray, w: Int, h: Int): Float {
        var gradSum = 0f
        for (y in 1 until h - 1 step 2) {
            for (x in 1 until w - 1 step 2) {
                val c = (px[y * w + x] shr 8) and 0xFF
                val n = (px[(y - 1) * w + x] shr 8) and 0xFF
                val e = (px[y * w + x + 1] shr 8) and 0xFF
                gradSum += abs(c - n) + abs(c - e)
            }
        }
        return max(gradSum, 1f)
    }
}
