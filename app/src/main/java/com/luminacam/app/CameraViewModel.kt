package com.luminacam.app

import android.annotation.SuppressLint
import android.app.Application
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.hardware.camera2.CaptureResult
import android.os.Environment
import android.os.Trace
import android.provider.MediaStore
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageProxy
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.view.PreviewView
import androidx.compose.ui.geometry.Offset
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import com.luminacam.camera.CameraCaptureMode
import com.luminacam.camera.CameraHardwareProfile
import com.luminacam.camera.DevicePerformanceTier
import com.luminacam.camera.FlagshipCameraSessionManager
import com.luminacam.camera.FlashControlMode
import com.luminacam.camera.MotionPhotoMuxer
import com.luminacam.camera.MotionPhotoRingBufferRecorder
import com.luminacam.camera.ProManualParameters
import com.luminacam.camera.SmoothZoomController
import com.luminacam.camera.TimerDuration
import com.luminacam.camera.VideoAndFocusController
import com.luminacam.gallery.SuperResCropEditor
import com.luminacam.ml.SemanticDepthAndQrAnalyzer
import com.luminacam.ml.TileSuperResolutionEngine
import com.luminacam.processing.ColorScienceProfile
import com.luminacam.processing.DocumentAndPanoramaProcessor
import com.luminacam.processing.DocumentQuadDetector
import com.luminacam.processing.FrameBufferPool
import com.luminacam.processing.GyroHorizonAndEisTracker
import com.luminacam.processing.HdrPlusBurstProcessor
import com.luminacam.processing.Media3VideoPipeline
import com.luminacam.processing.MediaStorePhotoSaver
import com.luminacam.processing.MoonAstroProcessor
import com.luminacam.processing.OpenGlComputeIspEngine
import com.luminacam.processing.ProTelemetryAnalyzer
import com.luminacam.processing.ProTelemetryFrameData
import com.luminacam.processing.RawDngWriter
import com.luminacam.ui.FlagshipUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CameraViewModel(application: Application) : AndroidViewModel(application) {

    private val ctx = application.applicationContext
    val sessionManager = FlagshipCameraSessionManager(ctx)
    val videoFocusController = VideoAndFocusController(ctx)
    val gyroTracker = GyroHorizonAndEisTracker(ctx)
    val motionRingRecorder = MotionPhotoRingBufferRecorder(ctx)
    val superResEngine = TileSuperResolutionEngine(ctx)
    val mlAnalyzer = SemanticDepthAndQrAnalyzer(ctx)
    val cropEditor = SuperResCropEditor(superResEngine)

    private val hdrProcessor = HdrPlusBurstProcessor()
    private val moonProcessor = MoonAstroProcessor()
    private val gpuIspEngine = OpenGlComputeIspEngine()
    private val media3VideoPipeline = Media3VideoPipeline(ctx)

    private var hardwareProfile: CameraHardwareProfile? = null
    private var zoomController: SmoothZoomController? = null
    private var activeCamera: Camera? = null
    private var boundVideoCapture: VideoCapture<Recorder>? = null
    private var previewView: PreviewView? = null
    private var lifecycleOwner: LifecycleOwner? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK
    private var digitalSuperResFactor = 1.0f
    private var frameIndex = 0L
    private var recordingTimerJob: Job? = null
    private val panoramaBuffer = mutableListOf<Bitmap>()

    private val _uiState = MutableStateFlow(FlagshipUiState())
    val uiState: StateFlow<FlagshipUiState> = _uiState.asStateFlow()

    private val _proTelemetry = MutableStateFlow<ProTelemetryFrameData?>(null)
    val proTelemetry: StateFlow<ProTelemetryFrameData?> = _proTelemetry.asStateFlow()

    private val _isGalleryOpen = MutableStateFlow(false)
    val isGalleryOpen: StateFlow<Boolean> = _isGalleryOpen.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.Default) {
            gpuIspEngine.initialize()
            superResEngine.initialize()
            mlAnalyzer.initialize()
        }
        gyroTracker.start()
        observeThermalAndCaptureMetadata()
    }

    private fun observeThermalAndCaptureMetadata() {
        viewModelScope.launch {
            sessionManager.thermalLevel.collect { thermal ->
                val tier = hardwareProfile?.performanceTier ?: DevicePerformanceTier.MID
                _uiState.update { it.copy(enableGlassBlur = tier != DevicePerformanceTier.LOW && thermal < 3) }
            }
        }
        viewModelScope.launch {
            sessionManager.latestCaptureResult.collect { result ->
                val focusDist = result?.get(CaptureResult.LENS_FOCUS_DISTANCE) ?: 0f
                val macroTriggered = focusDist > 5.5f && _uiState.value.currentZoom <= 1.5f
                if (macroTriggered != _uiState.value.isMacroActive) {
                    _uiState.update { it.copy(isMacroActive = macroTriggered) }
                }
            }
        }
    }

    fun bindCamera(owner: LifecycleOwner, view: PreviewView) {
        lifecycleOwner = owner
        previewView = view
        viewModelScope.launch {
            val profile = sessionManager.preWarm(owner)
            hardwareProfile = profile
            val opticalStops = profile.physicalLenses.map { it.equivalentZoomRatio }.ifEmpty { listOf(1.0f) }

            zoomController = SmoothZoomController(
                hardwareZoomRange = profile.zoomRange.lower..profile.zoomRange.upper,
                opticalStops = opticalStops,
                onDigitalSuperResRequested = { ratio -> digitalSuperResFactor = ratio },
                onHighZoomStabilizationChanged = { }
            ).also { ctrl ->
                viewModelScope.launch {
                    ctrl.currentZoom.collect { z -> _uiState.update { it.copy(currentZoom = z) } }
                }
            }

            _uiState.update {
                it.copy(
                    opticalStops = opticalStops,
                    supportsHighRes50Mp = profile.supportsHighRes50Mp,
                    supportsRawDng = profile.supportsRawDng,
                    enableGlassBlur = profile.performanceTier != DevicePerformanceTier.LOW
                )
            }
            rebindSession()
            motionRingRecorder.startBuffering(enableAudio = true)
        }
    }

    private fun rebindSession() {
        val owner = lifecycleOwner ?: return
        val view = previewView ?: return
        val profile = hardwareProfile ?: return
        val state = _uiState.value

        val isVideoMode = state.activeMode in setOf(
            CameraCaptureMode.VIDEO,
            CameraCaptureMode.CINEMATIC,
            CameraCaptureMode.SLOW_MO,
            CameraCaptureMode.TIME_LAPSE
        )

        val videoCap = if (isVideoMode) {
            videoFocusController.buildVideoCaptureUseCase(state.activeMode == CameraCaptureMode.SLOW_MO)
        } else null
        boundVideoCapture = videoCap

        val camera = sessionManager.bindUnifiedSession(
            lifecycleOwner = owner,
            surfaceProvider = view.surfaceProvider,
            mode = state.activeMode,
            profile = profile,
            lensFacing = lensFacing,
            highRes50MpEnabled = state.isHighRes50Mp,
            enableRawDng = state.isRawDngEnabled,
            flashMode = ImageCapture.FLASH_MODE_AUTO,
            videoCapture = videoCap,
            onRealtimeFrame = { proxy -> handleRealtimeAnalysisFrame(proxy) }
        )
        activeCamera = camera
        if (camera != null) {
            zoomController?.attachCamera(camera, view)
            videoFocusController.applyFlashMode(camera, null, state.flashMode)
        }
    }

    private fun handleRealtimeAnalysisFrame(image: ImageProxy) {
        try {
            frameIndex++
            val state = _uiState.value
            if (state.isMotionPhotoEnabled && !state.isRecordingVideo) {
                motionRingRecorder.offerCameraFrame(image)
            }
            _uiState.update { it.copy(rollDegrees = gyroTracker.rollDegrees) }

            if (frameIndex % 6L == 0L) {
                val yPlane = image.planes[0]
                val size = yPlane.buffer.remaining()
                val yBytes = FrameBufferPool.obtainByteArray(size)
                try {
                    yPlane.buffer.get(yBytes)
                    when (state.activeMode) {
                        CameraCaptureMode.PRO -> {
                            _proTelemetry.value = ProTelemetryAnalyzer.analyzeFrame(
                                yBytes = yBytes,
                                width = image.width,
                                height = image.height,
                                enableFocusPeaking = true,
                                enableZebra = true
                            )
                        }
                        CameraCaptureMode.DOCUMENT -> {
                            val quad = DocumentQuadDetector.detectDocumentBounds(yBytes, image.width, image.height)
                            _uiState.update { it.copy(documentQuadNorm = quad) }
                        }
                        else -> Unit
                    }

                    if (frameIndex % 18L == 0L && state.activeMode != CameraCaptureMode.MOON) {
                        val thumb = lumaBytesToSmallBitmap(yBytes, image.width, image.height)
                        val moonRes = moonProcessor.detectLunarDisk(thumb)
                        thumb.recycle()
                        if (moonRes.confidence != state.moonDetectedConfidence) {
                            _uiState.update { it.copy(moonDetectedConfidence = moonRes.confidence) }
                        }
                    }

                    val qr = mlAnalyzer.scanQrFromLuma(yBytes, image.width, image.height)
                    if (qr != state.detectedQrText) {
                        _uiState.update { it.copy(detectedQrText = qr) }
                    }
                } finally {
                    FrameBufferPool.recycleByteArray(yBytes)
                }
            }
        } finally {
            image.close()
        }
    }

    private fun lumaBytesToSmallBitmap(yBytes: ByteArray, w: Int, h: Int): Bitmap {
        val sw = w / 8
        val sh = h / 8
        val px = IntArray(sw * sh)
        for (y in 0 until sh) {
            val rowOff = (y * 8) * w
            for (x in 0 until sw) {
                val v = yBytes[rowOff + x * 8].toInt() and 0xFF
                px[y * sw + x] = Color.rgb(v, v, v)
            }
        }
        return Bitmap.createBitmap(px, sw, sh, Bitmap.Config.ARGB_8888)
    }

    fun selectMode(mode: CameraCaptureMode) {
        if (_uiState.value.isRecordingVideo) return
        panoramaBuffer.forEach { it.recycle() }
        panoramaBuffer.clear()
        _uiState.update { it.copy(activeMode = mode, panoramaStripsCaptured = 0) }
        if (mode == CameraCaptureMode.MOON) {
            zoomController?.setTargetZoom(15f, snapToOpticalDetent = false)
        }
        rebindSession()
    }

    fun setZoom(target: Float) = zoomController?.setTargetZoom(target, snapToOpticalDetent = true)
    fun pinchZoom(scaleFactor: Float) = zoomController?.onPinchScale(scaleFactor)

    fun tapToFocus(normOffset: Offset, lockAeAf: Boolean) {
        _uiState.update { it.copy(focusPointNorm = normOffset, isAeAfLocked = lockAeAf) }
        val view = previewView ?: return
        val point = view.meteringPointFactory.createPoint(normOffset.x * view.width, normOffset.y * view.height)
        videoFocusController.focusAndMeter(activeCamera, point, lockAeAf)
    }

    fun unlockAeAf() {
        _uiState.update { it.copy(isAeAfLocked = false) }
        videoFocusController.unlockAeAf(activeCamera)
    }

    fun flipCamera() {
        if (_uiState.value.isRecordingVideo) return
        lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
            CameraSelector.LENS_FACING_FRONT
        } else {
            CameraSelector.LENS_FACING_BACK
        }
        rebindSession()
    }

    fun cycleFlashMode() {
        val entries = FlashControlMode.entries
        val next = entries[(_uiState.value.flashMode.ordinal + 1) % entries.size]
        _uiState.update { it.copy(flashMode = next) }
        videoFocusController.applyFlashMode(activeCamera, null, next)
    }

    fun cycleTimerDuration() {
        val entries = TimerDuration.entries
        val next = entries[(_uiState.value.timerDuration.ordinal + 1) % entries.size]
        _uiState.update { it.copy(timerDuration = next) }
    }

    fun toggleGrid() = _uiState.update { it.copy(showGrid = !it.showGrid) }
    fun updateProParams(params: ProManualParameters) {
        _uiState.update { it.copy(proParams = params) }
        sessionManager.applyProParameters(params)
    }
    fun setBokehFStop(fStop: Float) = _uiState.update { it.copy(bokehFStop = fStop) }
    fun setColorProfile(profile: ColorScienceProfile) = _uiState.update { it.copy(colorProfile = profile) }
    fun toggleMotionPhoto() = _uiState.update { it.copy(isMotionPhotoEnabled = !it.isMotionPhotoEnabled) }
    fun toggleHighRes50Mp() {
        _uiState.update { it.copy(isHighRes50Mp = !it.isHighRes50Mp) }
        rebindSession()
    }
    fun toggleRawDng() {
        _uiState.update { it.copy(isRawDngEnabled = !it.isRawDngEnabled) }
        rebindSession()
    }
    fun setFoldableTabletop(isTabletop: Boolean) = _uiState.update { it.copy(isFoldableTabletop = isTabletop) }
    fun openGallery(open: Boolean) { _isGalleryOpen.value = open }

    fun triggerCapture() {
        val state = _uiState.value
        val isVideoMode = state.activeMode in setOf(
            CameraCaptureMode.VIDEO,
            CameraCaptureMode.CINEMATIC,
            CameraCaptureMode.SLOW_MO,
            CameraCaptureMode.TIME_LAPSE
        )

        if (isVideoMode) {
            toggleVideoRecording()
            return
        }

        viewModelScope.launch(Dispatchers.Default) {
            val waitSeconds = _uiState.value.timerDuration.seconds
            if (waitSeconds > 0) {
                for (sec in waitSeconds downTo 1) {
                    _uiState.update { it.copy(countdownRemaining = sec) }
                    delay(1000L)
                }
                _uiState.update { it.copy(countdownRemaining = 0) }
            }
            executePhotoPipeline()
        }
    }

    private fun toggleVideoRecording() {
        val currentlyRecording = _uiState.value.isRecordingVideo
        if (currentlyRecording) {
            recordingTimerJob?.cancel()
            videoFocusController.stopRecording()
            _uiState.update { it.copy(isRecordingVideo = false, recordingElapsedSec = 0) }
        } else {
            val videoCapture = boundVideoCapture ?: return
            _uiState.update { it.copy(isRecordingVideo = true, recordingElapsedSec = 0) }
            recordingTimerJob = viewModelScope.launch {
                while (true) {
                    delay(1000L)
                    _uiState.update { it.copy(recordingElapsedSec = it.recordingElapsedSec + 1) }
                }
            }
            val speed = when (_uiState.value.activeMode) {
                CameraCaptureMode.SLOW_MO -> 0.25f
                CameraCaptureMode.TIME_LAPSE -> 8.0f
                else -> 1.0f
            }
            videoFocusController.startRecordingToCache(
                videoCapture = videoCapture,
                withAudio = speed == 1.0f
            ) { rawUri ->
                if (rawUri != null) {
                    viewModelScope.launch(Dispatchers.IO) {
                        _uiState.update { it.copy(isProcessingInBackground = true) }
                        val outFile = File(ctx.cacheDir, "final_vid_${System.currentTimeMillis()}.mp4")
                        val result = media3VideoPipeline.transcodeAndFinalizeVideo(rawUri, outFile, speed)
                        result.onSuccess { processedFile ->
                            saveVideoToMediaStore(processedFile)
                            processedFile.delete()
                        }
                        File(rawUri.path ?: "").delete()
                        _uiState.update { it.copy(isProcessingInBackground = false) }
                    }
                }
            }
        }
    }

    private fun saveVideoToMediaStore(videoFile: File) {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "VID_${timestamp}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/LuminaCam")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return
        resolver.openOutputStream(uri)?.use { out ->
            videoFile.inputStream().use { input -> input.copyTo(out) }
        }
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
    }

    @SuppressLint("UnsafeOptInUsageError")
    private suspend fun executePhotoPipeline() {
        val state = _uiState.value
        Trace.beginSection("LuminaCam::FullPhotoPipeline")
        _uiState.update { it.copy(isProcessingInBackground = true) }
        try {
            val isMoon = state.activeMode == CameraCaptureMode.MOON
            val isNight = state.activeMode == CameraCaptureMode.NIGHT
            val isDoc = state.activeMode == CameraCaptureMode.DOCUMENT
            val isPano = state.activeMode == CameraCaptureMode.PANORAMA

            if (state.isRawDngEnabled && hardwareProfile?.supportsRawDng == true) {
                val rawProxy = sessionManager.captureSingleRawFrame()
                val chars = sessionManager.getCameraCharacteristics(lensFacing)
                val capResult = sessionManager.latestCaptureResult.value
                val rawImg = rawProxy?.image
                if (chars != null && capResult != null && rawImg != null) {
                    RawDngWriter.saveRawDngToMediaStore(ctx, chars, capResult, rawImg)
                }
                rawProxy?.close()
            }

            val burstCount = when {
                isMoon -> 12
                isNight -> 6
                isDoc || isPano -> 1
                else -> 3
            }
            val evBracket = when {
                isMoon -> listOf(-6, -6, -6)
                isNight -> listOf(0, 0, 2)
                else -> listOf(0, -2, 1)
            }

            val burstFrames = sessionManager.captureMultiFrameBurst(burstCount, evBracket)
            if (burstFrames.isEmpty()) return

            if (isPano) {
                val strip = hdrProcessor.mergeBurstToLinearRgb(burstFrames)
                panoramaBuffer.add(strip)
                _uiState.update { it.copy(panoramaStripsCaptured = panoramaBuffer.size) }
                if (panoramaBuffer.size < 3) return

                val stitched = DocumentAndPanoramaProcessor.stitchHorizontalPanorama(panoramaBuffer)
                panoramaBuffer.forEach { it.recycle() }
                panoramaBuffer.clear()
                _uiState.update { it.copy(panoramaStripsCaptured = 0) }
                MediaStorePhotoSaver.saveProcessedPhoto(
                    context = ctx,
                    bitmap = stitched,
                    preferHeic = true,
                    motionPhotoBytes = null,
                    iso = state.proParams.iso,
                    exposureTimeNs = state.proParams.shutterSpeedNs,
                    focalLengthMm = 4.7f
                )
                stitched.recycle()
                return
            }

            if (isDoc) {
                val rawDoc = hdrProcessor.mergeBurstToLinearRgb(burstFrames)
                val scanned = DocumentAndPanoramaProcessor.rectifyDocument(rawDoc, state.documentQuadNorm)
                rawDoc.recycle()
                MediaStorePhotoSaver.saveProcessedPhoto(
                    context = ctx,
                    bitmap = scanned,
                    preferHeic = false,
                    motionPhotoBytes = null,
                    iso = state.proParams.iso,
                    exposureTimeNs = state.proParams.shutterSpeedNs,
                    focalLengthMm = 4.7f
                )
                scanned.recycle()
                return
            }

            val mergedBitmap: Bitmap = if (isMoon) {
                val bitmaps = burstFrames.map { proxy -> hdrProcessor.mergeBurstToLinearRgb(listOf(proxy)) }
                moonProcessor.stackAndDeconvolveMoonFrames(bitmaps, iterations = 6).also {
                    bitmaps.forEach { b -> b.recycle() }
                }
            } else {
                hdrProcessor.mergeBurstToLinearRgb(burstFrames)
            }

            val srBitmap = if (digitalSuperResFactor > 1.15f) {
                superResEngine.enhanceBitmap(mergedBitmap, targetScale = 2.0f).also { mergedBitmap.recycle() }
            } else {
                mergedBitmap
            }

            val semantics = mlAnalyzer.segmentSemantics(srBitmap)
            val depthMap = if (state.activeMode == CameraCaptureMode.CINEMATIC ||
                state.activeMode == CameraCaptureMode.PORTRAIT
            ) {
                mlAnalyzer.estimateNormalizedDepthMap(srBitmap)
            } else null

            val finalIspBitmap = gpuIspEngine.processPhotoGpu(
                inputBitmap = srBitmap,
                depthBitmap = depthMap,
                skinMaskBitmap = semantics?.skinMask,
                profile = state.colorProfile,
                denoiseStrength = if (isNight) 1.35f else 0.85f,
                sharpenStrength = 0.65f,
                bokehFStop = if (depthMap != null) state.bokehFStop else 16.0f,
                focusPointX = state.focusPointNorm.x,
                focusPointY = state.focusPointNorm.y
            )

            srBitmap.recycle()
            semantics?.skinMask?.recycle()
            semantics?.subjectForegroundMask?.recycle()
            depthMap?.recycle()

            var motionBytes: ByteArray? = null
            if (state.isMotionPhotoEnabled && !isMoon) {
                val mp4File = motionRingRecorder.captureThreeSecondClip()
                if (mp4File != null) {
                    val jpegBytes = ByteArrayOutputStream().use {
                        finalIspBitmap.compress(Bitmap.CompressFormat.JPEG, 96, it)
                        it.toByteArray()
                    }
                    motionBytes = MotionPhotoMuxer.buildMotionPhotoBytes(jpegBytes, mp4File)
                    mp4File.delete()
                }
            }

            MediaStorePhotoSaver.saveProcessedPhoto(
                context = ctx,
                bitmap = finalIspBitmap,
                preferHeic = true,
                motionPhotoBytes = motionBytes,
                iso = state.proParams.iso,
                exposureTimeNs = state.proParams.shutterSpeedNs,
                focalLengthMm = hardwareProfile?.physicalLenses?.firstOrNull()?.focalLengthMm ?: 4.7f
            )
            finalIspBitmap.recycle()
        } finally {
            _uiState.update { it.copy(isProcessingInBackground = false) }
            Trace.endSection()
        }
    }

    override fun onCleared() {
        super.onCleared()
        zoomController?.release()
        gyroTracker.stop()
        motionRingRecorder.release()
        gpuIspEngine.release()
        superResEngine.close()
        mlAnalyzer.close()
        sessionManager.release()
    }
}
