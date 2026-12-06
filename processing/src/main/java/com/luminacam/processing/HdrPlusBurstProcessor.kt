package com.luminacam.processing

import android.graphics.Bitmap
import android.graphics.Color
import androidx.camera.core.ImageProxy
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class HdrPlusBurstProcessor {

    fun mergeBurstToLinearRgb(frames: List<ImageProxy>): Bitmap {
        require(frames.isNotEmpty()) { "Burst frame tidak boleh kosong." }
        if (frames.size == 1) {
            return yuvToBitmap(frames[0]).also { frames[0].close() }
        }

        val bitmaps = frames.map { proxy ->
            val bmp = yuvToBitmap(proxy)
            proxy.close()
            bmp
        }
        val sharpnessScores = bitmaps.map { computeSharpnessScore(it) }
        val baseIndex = sharpnessScores.indices.maxByOrNull { sharpnessScores[it] } ?: 0
        val baseBmp = bitmaps[baseIndex]

        val width = baseBmp.width
        val height = baseBmp.height
        val basePixels = IntArray(width * height)
        baseBmp.getPixels(basePixels, 0, width, 0, 0, width, height)

        val accumR = FloatArray(width * height)
        val accumG = FloatArray(width * height)
        val accumB = FloatArray(width * height)
        val accumWeight = FloatArray(width * height)

        for (i in basePixels.indices) {
            val c = basePixels[i]
            accumR[i] = ((c shr 16) and 0xFF).toFloat()
            accumG[i] = ((c shr 8) and 0xFF).toFloat()
            accumB[i] = (c and 0xFF).toFloat()
            accumWeight[i] = 1.0f
        }

        val tileSize = 16
        val searchRadius = 8
        val noiseSigma = 18.0f

        for (fIdx in bitmaps.indices) {
            if (fIdx == baseIndex) continue
            val altPixels = IntArray(width * height)
            bitmaps[fIdx].getPixels(altPixels, 0, width, 0, 0, width, height)

            for (ty in 0 until height step tileSize) {
                for (tx in 0 until width step tileSize) {
                    val (dx, dy) = findBestTileOffset(
                        basePixels, altPixels, width, height, tx, ty, tileSize, searchRadius
                    )

                    val maxY = min(ty + tileSize, height)
                    val maxX = min(tx + tileSize, width)
                    for (y in ty until maxY) {
                        val sy = (y + dy).coerceIn(0, height - 1)
                        for (x in tx until maxX) {
                            val sx = (x + dx).coerceIn(0, width - 1)
                            val baseIdx = y * width + x
                            val altIdx = sy * width + sx

                            val bc = basePixels[baseIdx]
                            val ac = altPixels[altIdx]

                            val br = (bc shr 16) and 0xFF
                            val bg = (bc shr 8) and 0xFF
                            val bb = bc and 0xFF

                            val ar = (ac shr 16) and 0xFF
                            val ag = (ac shr 8) and 0xFF
                            val ab = ac and 0xFF

                            val lumaDiff = abs((0.299f * (br - ar) + 0.587f * (bg - ag) + 0.114f * (bb - ab)))
                            val ghostWeight = exp(-(lumaDiff * lumaDiff) / (2f * noiseSigma * noiseSigma))

                            if (ghostWeight > 0.08f) {
                                accumR[baseIdx] += ar * ghostWeight
                                accumG[baseIdx] += ag * ghostWeight
                                accumB[baseIdx] += ab * ghostWeight
                                accumWeight[baseIdx] += ghostWeight
                            }
                        }
                    }
                }
            }
        }

        val outPixels = IntArray(width * height)
        for (i in outPixels.indices) {
            val w = max(accumWeight[i], 1e-4f)
            val r = (accumR[i] / w).roundToInt().coerceIn(0, 255)
            val g = (accumG[i] / w).roundToInt().coerceIn(0, 255)
            val b = (accumB[i] / w).roundToInt().coerceIn(0, 255)
            outPixels[i] = Color.rgb(r, g, b)
        }

        bitmaps.forEach { if (it != baseBmp) it.recycle() }
        baseBmp.recycle()

        return Bitmap.createBitmap(outPixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun findBestTileOffset(
        base: IntArray,
        alt: IntArray,
        width: Int,
        height: Int,
        tx: Int,
        ty: Int,
        tileSize: Int,
        radius: Int
    ): Pair<Int, Int> {
        var bestDx = 0
        var bestDy = 0
        var minSad = Long.MAX_VALUE

        for (dy in -radius..radius step 2) {
            for (dx in -radius..radius step 2) {
                var sad = 0L
                val maxY = min(ty + tileSize, height)
                val maxX = min(tx + tileSize, width)
                for (y in ty until maxY step 2) {
                    val sy = (y + dy).coerceIn(0, height - 1)
                    for (x in tx until maxX step 2) {
                        val sx = (x + dx).coerceIn(0, width - 1)
                        val bG = (base[y * width + x] shr 8) and 0xFF
                        val aG = (alt[sy * width + sx] shr 8) and 0xFF
                        sad += abs(bG - aG)
                    }
                }
                if (sad < minSad) {
                    minSad = sad
                    bestDx = dx
                    bestDy = dy
                }
            }
        }
        return bestDx to bestDy
    }

    private fun computeSharpnessScore(bitmap: Bitmap): Float {
        val w = bitmap.width
        val h = bitmap.height
        val cx = w / 2
        val cy = h / 2
        val halfBox = min(w, h) / 6
        var energy = 0f
        for (y in (cy - halfBox) until (cy + halfBox) step 2) {
            for (x in (cx - halfBox) until (cx + halfBox) step 2) {
                val c = (bitmap.getPixel(x, y) shr 8) and 0xFF
                val r = (bitmap.getPixel(x + 1, y) shr 8) and 0xFF
                val d = (bitmap.getPixel(x, y + 1) shr 8) and 0xFF
                val gx = r - c
                val gy = d - c
                energy += (gx * gx + gy * gy)
            }
        }
        return energy
    }

    private fun yuvToBitmap(image: ImageProxy): Bitmap {
        val width = image.width
        val height = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuf: ByteBuffer = yPlane.buffer
        val uBuf: ByteBuffer = uPlane.buffer
        val vBuf: ByteBuffer = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val uvRowStride = uPlane.rowStride
        val uvPixelStride = uPlane.pixelStride

        val argb = IntArray(width * height)
        for (y in 0 until height) {
            val yRowOffset = y * yRowStride
            val uvRowOffset = (y shr 1) * uvRowStride
            for (x in 0 until width) {
                val yVal = (yBuf.get(yRowOffset + x).toInt() and 0xFF) - 16
                val uvOffset = uvRowOffset + (x shr 1) * uvPixelStride
                val uVal = (uBuf.get(uvOffset).toInt() and 0xFF) - 128
                val vVal = (vBuf.get(uvOffset).toInt() and 0xFF) - 128

                val y1192 = 1192 * max(0, yVal)
                val r = ((y1192 + 1634 * vVal) shr 10).coerceIn(0, 255)
                val g = ((y1192 - 833 * vVal - 400 * uVal) shr 10).coerceIn(0, 255)
                val b = ((y1192 + 2066 * uVal) shr 10).coerceIn(0, 255)
                argb[y * width + x] = Color.rgb(r, g, b)
            }
        }
        return Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
    }
}
