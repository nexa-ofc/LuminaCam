package com.luminacam.camera

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CaptureRequest
import android.net.Uri
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.MeteringPoint
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import java.io.File
import java.util.concurrent.TimeUnit

enum class FlashControlMode { OFF, AUTO, ON, TORCH }
enum class TimerDuration(val seconds: Int, val label: String) {
    OFF(0, "Off"),
    THREE(3, "3s"),
    TEN(10, "10s")
}

@OptIn(ExperimentalCamera2Interop::class)
class VideoAndFocusController(private val context: Context) {

    private var activeRecording: Recording? = null
    private var currentRawVideoFile: File? = null

    fun buildVideoCaptureUseCase(isHighFrameRate: Boolean): VideoCapture<Recorder> {
        val qualitySelector = QualitySelector.fromOrderedList(
            listOf(Quality.UHD, Quality.FHD, Quality.HD),
            FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)
        )
        val recorder = Recorder.Builder()
            .setQualitySelector(qualitySelector)
            .build()

        return VideoCapture.withOutput(recorder)
    }

    @SuppressLint("MissingPermission")
    fun startRecordingToCache(
        videoCapture: VideoCapture<Recorder>,
        withAudio: Boolean,
        onRecordingFinalized: (Uri?) -> Unit
    ) {
        if (activeRecording != null) return
        val rawFile = File(context.cacheDir, "raw_vid_${System.currentTimeMillis()}.mp4")
        currentRawVideoFile = rawFile

        val outputOptions = FileOutputOptions.Builder(rawFile).build()
        var pending = videoCapture.output.prepareRecording(context, outputOptions)
        if (withAudio) {
            pending = pending.withAudioEnabled()
        }

        activeRecording = pending.start(ContextCompat.getMainExecutor(context)) { event ->
            if (event is VideoRecordEvent.Finalize) {
                activeRecording = null
                if (!event.hasError()) {
                    onRecordingFinalized(Uri.fromFile(rawFile))
                } else {
                    rawFile.delete()
                    onRecordingFinalized(null)
                }
            }
        }
    }

    fun stopRecording() {
        activeRecording?.stop()
        activeRecording = null
    }

    fun applyFlashMode(camera: Camera?, imageCapture: ImageCapture?, mode: FlashControlMode) {
        when (mode) {
            FlashControlMode.OFF -> {
                camera?.cameraControl?.enableTorch(false)
                imageCapture?.flashMode = ImageCapture.FLASH_MODE_OFF
            }
            FlashControlMode.AUTO -> {
                camera?.cameraControl?.enableTorch(false)
                imageCapture?.flashMode = ImageCapture.FLASH_MODE_AUTO
            }
            FlashControlMode.ON -> {
                camera?.cameraControl?.enableTorch(false)
                imageCapture?.flashMode = ImageCapture.FLASH_MODE_ON
            }
            FlashControlMode.TORCH -> {
                imageCapture?.flashMode = ImageCapture.FLASH_MODE_OFF
                camera?.cameraControl?.enableTorch(true)
            }
        }
    }

    fun focusAndMeter(camera: Camera?, point: MeteringPoint, lockAeAf: Boolean) {
        val cam = camera ?: return
        val builder = FocusMeteringAction.Builder(
            point,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AWB
        )
        if (lockAeAf) {
            builder.disableAutoCancel()
        } else {
            builder.setAutoCancelDuration(4, TimeUnit.SECONDS)
        }
        cam.cameraControl.startFocusAndMetering(builder.build())
    }

    fun unlockAeAf(camera: Camera?) {
        val cam = camera ?: return
        cam.cameraControl.cancelFocusAndMetering()
        val c2 = Camera2CameraControl.from(cam.cameraControl)
        val opts = CaptureRequestOptions.Builder()
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, false)
            .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, false)
            .build()
        c2.setCaptureRequestOptions(opts)
    }
}
