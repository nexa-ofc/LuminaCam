package com.luminacam.ml

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

data class SemanticMasks(
    val skinMask: Bitmap,
    val subjectForegroundMask: Bitmap
)

class SemanticDepthAndQrAnalyzer(private val context: Context) {

    private var segmenter: ImageSegmenter? = null
    private var depthInterpreter: Interpreter? = null
    private var depthGpuDelegate: GpuDelegate? = null
    private val qrReader = MultiFormatReader()
    private val depthInputSize = 256

    fun initialize() {
        runCatching {
            val baseOptions = BaseOptions.builder()
                .setModelAssetPath("selfie_multiclass_256x256.tflite")
                .setDelegate(Delegate.GPU)
                .build()
            val options = ImageSegmenter.ImageSegmenterOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.IMAGE)
                .setOutputConfidenceMasks(true)
                .build()
            segmenter = ImageSegmenter.createFromOptions(context, options)
        }

        runCatching {
            val afd = context.assets.openFd("depth_anything_v2_small_fp16.tflite")
            val mapped: MappedByteBuffer = FileInputStream(afd.fileDescriptor).channel.map(
                FileChannel.MapMode.READ_ONLY, afd.startOffset, afd.declaredLength
            )
            val opts = Interpreter.Options().apply {
                runCatching {
                    val delegate = GpuDelegate()
                    depthGpuDelegate = delegate
                    addDelegate(delegate)
                }.onFailure { setNumThreads(4) }
            }
            depthInterpreter = Interpreter(mapped, opts)
        }
    }

    fun segmentSemantics(bitmap: Bitmap): SemanticMasks? {
        val seg = segmenter ?: return null
        val mpImage = BitmapImageBuilder(bitmap).build()
        val result = seg.segment(mpImage)
        val masks = result.confidenceMasks().orElse(null) ?: return null
        if (masks.isEmpty()) return null

        val w = masks[0].width
        val h = masks[0].height
        val skinPixels = IntArray(w * h)
        val fgPixels = IntArray(w * h)

        val bgBuf = com.google.mediapipe.framework.image.ByteBufferExtractor.extract(masks[0]).asFloatBuffer()
        val faceBuf = if (masks.size > 3) {
            com.google.mediapipe.framework.image.ByteBufferExtractor.extract(masks[3]).asFloatBuffer()
        } else null

        for (i in 0 until w * h) {
            val fgProb = (1.0f - bgBuf.get(i)).coerceIn(0f, 1f)
            val skinProb = (faceBuf?.get(i) ?: 0f).coerceIn(0f, 1f)
            val fgByte = (fgProb * 255f).toInt()
            val skinByte = (skinProb * 255f).toInt()
            fgPixels[i] = Color.rgb(fgByte, fgByte, fgByte)
            skinPixels[i] = Color.rgb(skinByte, skinByte, skinByte)
        }

        return SemanticMasks(
            skinMask = Bitmap.createBitmap(skinPixels, w, h, Bitmap.Config.ARGB_8888),
            subjectForegroundMask = Bitmap.createBitmap(fgPixels, w, h, Bitmap.Config.ARGB_8888)
        )
    }

    fun estimateNormalizedDepthMap(bitmap: Bitmap): Bitmap? {
        val interp = depthInterpreter ?: return null
        val resized = Bitmap.createScaledBitmap(bitmap, depthInputSize, depthInputSize, true)
        val inBuf = ByteBuffer.allocateDirect(1 * depthInputSize * depthInputSize * 3 * 4)
            .order(ByteOrder.nativeOrder())

        for (y in 0 until depthInputSize) {
            for (x in 0 until depthInputSize) {
                val c = resized.getPixel(x, y)
                inBuf.putFloat((((c shr 16) and 0xFF) / 255f - 0.485f) / 0.229f)
                inBuf.putFloat((((c shr 8) and 0xFF) / 255f - 0.456f) / 0.224f)
                inBuf.putFloat(((c and 0xFF) / 255f - 0.406f) / 0.225f)
            }
        }
        inBuf.rewind()

        val outBuf = ByteBuffer.allocateDirect(1 * depthInputSize * depthInputSize * 4)
            .order(ByteOrder.nativeOrder())
        interp.run(inBuf, outBuf)
        outBuf.rewind()

        val rawDepth = FloatArray(depthInputSize * depthInputSize) { outBuf.float }
        val minD = rawDepth.minOrNull() ?: 0f
        val maxD = rawDepth.maxOrNull() ?: 1f
        val span = (maxD - minD).coerceAtLeast(1e-5f)

        val pixels = IntArray(rawDepth.size) { i ->
            val norm = (((rawDepth[i] - minD) / span) * 255f).toInt().coerceIn(0, 255)
            Color.rgb(norm, norm, norm)
        }
        resized.recycle()
        return Bitmap.createBitmap(pixels, depthInputSize, depthInputSize, Bitmap.Config.ARGB_8888)
    }

    fun scanQrFromLuma(yBytes: ByteArray, width: Int, height: Int): String? {
        return runCatching {
            val source = PlanarYUVLuminanceSource(
                yBytes, width, height, width / 4, height / 4, width / 2, height / 2, false
            )
            val binaryBitmap = BinaryBitmap(HybridBinarizer(source))
            qrReader.decodeWithState(binaryBitmap).text
        }.getOrNull().also { qrReader.reset() }
    }

    fun close() {
        segmenter?.close()
        depthInterpreter?.close()
        depthGpuDelegate?.close()
    }
}
