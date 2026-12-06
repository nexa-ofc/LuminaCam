package com.luminacam.ml

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class TileSuperResolutionEngine(
    private val context: Context,
    private val modelAssetName: String = "realesrgan_lite_x2_fp16.tflite"
) {
    private var interpreter: Interpreter? = null
    private var gpuDelegate: GpuDelegate? = null
    private val tileInputSize = 128
    private val scaleFactor = 2
    private val overlap = 16

    fun initialize(): Boolean {
        return runCatching {
            val modelBuffer = loadModelFile(modelAssetName)
            val options = Interpreter.Options().apply {
                val compatList = CompatibilityList()
                if (compatList.isDelegateSupportedOnThisDevice) {
                    val delegate = GpuDelegate(compatList.bestOptionsForThisDevice)
                    gpuDelegate = delegate
                    addDelegate(delegate)
                } else {
                    setNumThreads(4)
                    setUseXNNPACK(true)
                }
            }
            interpreter = Interpreter(modelBuffer, options)
            true
        }.getOrDefault(false)
    }

    fun enhanceBitmap(source: Bitmap, targetScale: Float = 2.0f): Bitmap {
        val activeInterpreter = interpreter
        if (activeInterpreter == null) {
            val outW = (source.width * targetScale).roundToInt()
            val outH = (source.height * targetScale).roundToInt()
            return Bitmap.createScaledBitmap(source, outW, outH, true)
        }

        val inW = source.width
        val inH = source.height
        val outW = inW * scaleFactor
        val outH = inH * scaleFactor

        val accumR = FloatArray(outW * outH)
        val accumG = FloatArray(outW * outH)
        val accumB = FloatArray(outW * outH)
        val accumW = FloatArray(outW * outH)

        val stride = tileInputSize - overlap
        val outTileSize = tileInputSize * scaleFactor
        val hanningWindow = build2DHanningWindow(outTileSize)

        val inputBuffer = ByteBuffer.allocateDirect(1 * tileInputSize * tileInputSize * 3 * 4)
            .order(ByteOrder.nativeOrder())
        val outputBuffer = ByteBuffer.allocateDirect(1 * outTileSize * outTileSize * 3 * 4)
            .order(ByteOrder.nativeOrder())

        var y = 0
        while (y < inH) {
            val tileY = min(y, max(0, inH - tileInputSize))
            var x = 0
            while (x < inW) {
                val tileX = min(x, max(0, inW - tileInputSize))

                fillInputBufferFromTile(source, tileX, tileY, tileInputSize, inputBuffer)
                outputBuffer.rewind()
                activeInterpreter.run(inputBuffer, outputBuffer)
                outputBuffer.rewind()

                val outBaseX = tileX * scaleFactor
                val outBaseY = tileY * scaleFactor

                for (oy in 0 until outTileSize) {
                    val dstY = outBaseY + oy
                    if (dstY >= outH) {
                        outputBuffer.position(outputBuffer.position() + outTileSize * 12)
                        continue
                    }
                    for (ox in 0 until outTileSize) {
                        val r = outputBuffer.float.coerceIn(0f, 1f)
                        val g = outputBuffer.float.coerceIn(0f, 1f)
                        val b = outputBuffer.float.coerceIn(0f, 1f)
                        val dstX = outBaseX + ox
                        if (dstX < outW) {
                            val w = hanningWindow[oy * outTileSize + ox]
                            val dstIdx = dstY * outW + dstX
                            accumR[dstIdx] += r * w
                            accumG[dstIdx] += g * w
                            accumB[dstIdx] += b * w
                            accumW[dstIdx] += w
                        }
                    }
                }
                if (x + tileInputSize >= inW) break
                x += stride
            }
            if (y + tileInputSize >= inH) break
            y += stride
        }

        val outPixels = IntArray(outW * outH)
        for (i in outPixels.indices) {
            val inv = 1f / max(accumW[i], 1e-4f)
            outPixels[i] = Color.rgb(
                (accumR[i] * inv * 255f).roundToInt().coerceIn(0, 255),
                (accumG[i] * inv * 255f).roundToInt().coerceIn(0, 255),
                (accumB[i] * inv * 255f).roundToInt().coerceIn(0, 255)
            )
        }
        val upscaled = Bitmap.createBitmap(outPixels, outW, outH, Bitmap.Config.ARGB_8888)
        return if (targetScale != 2.0f) {
            val finalW = (inW * targetScale).roundToInt().coerceAtLeast(1)
            val finalH = (inH * targetScale).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(upscaled, finalW, finalH, true).also { upscaled.recycle() }
        } else upscaled
    }

    private fun fillInputBufferFromTile(
        src: Bitmap,
        startX: Int,
        startY: Int,
        size: Int,
        buffer: ByteBuffer
    ) {
        buffer.rewind()
        for (dy in 0 until size) {
            val py = (startY + dy).coerceIn(0, src.height - 1)
            for (dx in 0 until size) {
                val px = (startX + dx).coerceIn(0, src.width - 1)
                val c = src.getPixel(px, py)
                buffer.putFloat(((c shr 16) and 0xFF) / 255f)
                buffer.putFloat(((c shr 8) and 0xFF) / 255f)
                buffer.putFloat((c and 0xFF) / 255f)
            }
        }
        buffer.rewind()
    }

    private fun build2DHanningWindow(size: Int): FloatArray {
        val win1D = FloatArray(size) { i ->
            (0.5 * (1.0 - cos(2.0 * PI * i / (size - 1)))).toFloat().coerceAtLeast(0.05f)
        }
        return FloatArray(size * size) { idx ->
            win1D[idx / size] * win1D[idx % size]
        }
    }

    private fun loadModelFile(assetName: String): MappedByteBuffer {
        val afd = context.assets.openFd(assetName)
        return FileInputStream(afd.fileDescriptor).channel.map(
            FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength
        )
    }

    fun close() {
        interpreter?.close()
        gpuDelegate?.close()
    }
}
