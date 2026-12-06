package com.luminacam.processing

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.Effect
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.CompletableDeferred
import java.io.File
import kotlin.math.abs

data class ProTelemetryFrameData(
    val lumaHistogram: FloatArray,
    val focusPeakingOverlay: Bitmap?,
    val zebraOverlay: Bitmap?
)

object ProTelemetryAnalyzer {

    fun analyzeFrame(
        yBytes: ByteArray,
        width: Int,
        height: Int,
        enableFocusPeaking: Boolean,
        enableZebra: Boolean
    ): ProTelemetryFrameData {
        val bins = IntArray(64)
        var maxBin = 1

        val overlayW = width / 4
        val overlayH = height / 4
        val peakingPx = if (enableFocusPeaking) IntArray(overlayW * overlayH) else null
        val zebraPx = if (enableZebra) IntArray(overlayW * overlayH) else null

        for (oy in 1 until overlayH - 1) {
            val sy = oy * 4
            val rowOff = sy * width
            for (ox in 1 until overlayW - 1) {
                val sx = ox * 4
                val c = yBytes[rowOff + sx].toInt() and 0xFF
                val binIdx = (c shr 2).coerceIn(0, 63)
                bins[binIdx]++
                if (bins[binIdx] > maxBin) maxBin = bins[binIdx]

                val idx = oy * overlayW + ox
                if (peakingPx != null) {
                    val left = yBytes[rowOff + sx - 2].toInt() and 0xFF
                    val right = yBytes[rowOff + sx + 2].toInt() and 0xFF
                    val up = yBytes[(sy - 2) * width + sx].toInt() and 0xFF
                    val down = yBytes[(sy + 2) * width + sx].toInt() and 0xFF
                    val edge = abs(right - left) + abs(down - up)
                    if (edge > 95) {
                        peakingPx[idx] = Color.argb(210, 0, 245, 212)
                    }
                }
                if (zebraPx != null && c >= 242) {
                    if ((ox + oy) % 4 == 0) {
                        zebraPx[idx] = Color.argb(190, 255, 65, 54)
                    }
                }
            }
        }

        val normalizedBins = FloatArray(64) { bins[it].toFloat() / maxBin.toFloat() }
        return ProTelemetryFrameData(
            lumaHistogram = normalizedBins,
            focusPeakingOverlay = peakingPx?.let { Bitmap.createBitmap(it, overlayW, overlayH, Bitmap.Config.ARGB_8888) },
            zebraOverlay = zebraPx?.let { Bitmap.createBitmap(it, overlayW, overlayH, Bitmap.Config.ARGB_8888) }
        )
    }
}

@OptIn(UnstableApi::class)
class Media3VideoPipeline(private val context: Context) {

    suspend fun transcodeAndFinalizeVideo(
        rawInputUri: Uri,
        outputFile: File,
        speedMultiplier: Float = 1.0f,
        preferHevc: Boolean = true
    ): Result<File> {
        val deferred = CompletableDeferred<Result<File>>()

        val videoEffects = buildList<Effect> {
            add(Presentation.createForHeight(1080))
            if (speedMultiplier != 1.0f) {
                add(SpeedChangeEffect(speedMultiplier))
            }
        }

        val audioProcessors = buildList<AudioProcessor> {
            if (speedMultiplier != 1.0f) {
                add(SonicAudioProcessor().apply { setSpeed(speedMultiplier) })
            }
        }

        val editedItem = EditedMediaItem.Builder(MediaItem.fromUri(rawInputUri))
            .setEffects(Effects(audioProcessors, videoEffects))
            .setRemoveAudio(speedMultiplier > 2.0f)
            .build()

        val transformer = Transformer.Builder(context)
            .setVideoMimeType(if (preferHevc) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    deferred.complete(Result.success(outputFile))
                }

                override fun onError(
                    composition: Composition,
                    exportResult: ExportResult,
                    exportException: ExportException
                ) {
                    deferred.complete(Result.failure(exportException))
                }
            })
            .build()

        transformer.start(editedItem, outputFile.absolutePath)
        return deferred.await()
    }
}
