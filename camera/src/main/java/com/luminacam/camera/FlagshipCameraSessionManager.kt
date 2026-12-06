package com.luminacam.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.os.Build
import android.os.PowerManager
import android.util.Range
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCase
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors

enum class CameraCaptureMode {
    PHOTO, VIDEO, PORTRAIT, NIGHT, PRO, CINEMATIC, PANORAMA, DOCUMENT, SLOW_MO, TIME_LAPSE, MOON
}

data class ProManualParameters(
    val isManualMode: Boolean = false,
    val iso: Int = 100,
    val shutterSpeedNs: Long = 10_000_000L,
    val focusDistanceDiopters: Float = 0f,
    val isManualFocus: Boolean = false,
    val whiteBalanceKelvin: Int = 5500,
    val isManualWb: Boolean = false,
    val evCompensationSteps: Int = 0
)

@OptIn(ExperimentalCamera2Interop::class)
class FlagshipCameraSessionManager(private val context: Context) {

    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val captureExecutor = Executors.newFixedThreadPool(2)

    private var cameraProvider: ProcessCameraProvider? = null
    private var extensionsManager: ExtensionsManager? = null
    private var activeCamera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var rawImageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null

    private val _thermalLevel = MutableStateFlow(0)
    val thermalLevel: StateFlow<Int> = _thermalLevel.asStateFlow()

    private val _latestCaptureResult = MutableStateFlow<TotalCaptureResult?>(null)
    val latestCaptureResult: StateFlow<TotalCaptureResult?> = _latestCaptureResult.asStateFlow()

    private var thermalListener: Any? = null

    init {
        registerThermalMonitor()
    }

    private fun registerThermalMonitor() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            val listener = PowerManager.OnThermalStatusChangedListener { status ->
                _thermalLevel.value = status
            }
            powerManager.addThermalStatusChangedListener(ContextCompat.getMainExecutor(context), listener)
            thermalListener = listener
        }
    }

    suspend fun preWarm(lifecycleOwner: LifecycleOwner): CameraHardwareProfile {
        val providerFuture = ProcessCameraProvider.getInstance(context)
        val provider = CompletableDeferred<ProcessCameraProvider>().apply {
            providerFuture.addListener({ complete(providerFuture.get()) }, ContextCompat.getMainExecutor(context))
        }.await()
        cameraProvider = provider

        val extFuture = ExtensionsManager.getInstanceAsync(context, provider)
        val extMgr = CompletableDeferred<ExtensionsManager>().apply {
            extFuture.addListener({ complete(extFuture.get()) }, ContextCompat.getMainExecutor(context))
        }.await()
        extensionsManager = extMgr

        return HardwareCapabilityDetector(context).detectProfile(provider, extMgr)
    }

    fun getCameraCharacteristics(lensFacing: Int): CameraCharacteristics? {
        val provider = cameraProvider ?: return null
        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        val info = provider.availableCameraInfos.firstOrNull { selector.filter(listOf(it)).isNotEmpty() } ?: return null
        val id = Camera2CameraInfo.from(info).cameraId
        val camMgr = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        return camMgr.getCameraCharacteristics(id)
    }

    @SuppressLint("UnsafeOptInUsageError")
    fun bindUnifiedSession(
        lifecycleOwner: LifecycleOwner,
        surfaceProvider: Preview.SurfaceProvider,
        mode: CameraCaptureMode,
        profile: CameraHardwareProfile,
        lensFacing: Int,
        highRes50MpEnabled: Boolean,
        enableRawDng: Boolean,
        flashMode: Int,
        videoCapture: VideoCapture<Recorder>?,
        onRealtimeFrame: (ImageProxy) -> Unit
    ): Camera? {
        val provider = cameraProvider ?: return null
        val extMgr = extensionsManager ?: return null

        val baseSelector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
        val isVideoMode = mode in setOf(
            CameraCaptureMode.VIDEO,
            CameraCaptureMode.CINEMATIC,
            CameraCaptureMode.SLOW_MO,
            CameraCaptureMode.TIME_LAPSE
        )

        val finalSelector = when {
            isVideoMode -> baseSelector
            mode == CameraCaptureMode.NIGHT && profile.supportsVendorNightExtension ->
                extMgr.getExtensionEnabledCameraSelector(baseSelector, ExtensionMode.NIGHT)
            mode == CameraCaptureMode.PORTRAIT && profile.supportsVendorBokehExtension ->
                extMgr.getExtensionEnabledCameraSelector(baseSelector, ExtensionMode.BOKEH)
            mode == CameraCaptureMode.PHOTO && profile.supportsVendorHdrExtension && _thermalLevel.value < 3 ->
                extMgr.getExtensionEnabledCameraSelector(baseSelector, ExtensionMode.HDR)
            else -> baseSelector
        }

        val previewBuilder = Preview.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)

        val targetFps = if (_thermalLevel.value >= 3) Range(30, 30) else Range(30, 60)
        Camera2Interop.Extender(previewBuilder)
            .setCaptureRequestOption(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, targetFps)
            .setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    _latestCaptureResult.value = result
                }
            })

        val preview = previewBuilder.build().apply {
            setSurfaceProvider(surfaceProvider)
        }

        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
            .build().apply {
                setAnalyzer(analysisExecutor) { proxy -> onRealtimeFrame(proxy) }
            }

        provider.unbindAll()

        val useCases = mutableListOf<UseCase>(preview)

        if (isVideoMode && videoCapture != null) {
            imageCapture = null
            rawImageCapture = null
            useCases.add(videoCapture)
            useCases.add(analysis)
        } else {
            val captureBuilder = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setFlashMode(flashMode)
                .setBufferFormat(ImageFormat.YUV_420_888)

            if (highRes50MpEnabled && profile.supportsHighRes50Mp && profile.highResSize != null) {
                captureBuilder.setTargetResolution(profile.highResSize)
            }
            val capture = captureBuilder.build()
            imageCapture = capture
            useCases.add(capture)

            if (enableRawDng && profile.supportsRawDng) {
                val rawCap = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setBufferFormat(ImageFormat.RAW_SENSOR)
                    .build()
                rawImageCapture = rawCap
                useCases.add(rawCap)
            } else {
                rawImageCapture = null
                useCases.add(analysis)
            }
        }

        imageAnalysis = analysis
        val camera = provider.bindToLifecycle(
            lifecycleOwner,
            finalSelector,
            *useCases.toTypedArray()
        )
        activeCamera = camera
        return camera
    }

    fun applyProParameters(params: ProManualParameters) {
        val cam = activeCamera ?: return
        val c2Control = Camera2CameraControl.from(cam.cameraControl)

        val optionsBuilder = CaptureRequestOptions.Builder()
        if (params.isManualMode) {
            optionsBuilder
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                .setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, params.iso)
                .setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, params.shutterSpeedNs)
        } else {
            optionsBuilder
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, params.evCompensationSteps)
        }

        if (params.isManualFocus) {
            optionsBuilder
                .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                .setCaptureRequestOption(CaptureRequest.LENS_FOCUS_DISTANCE, params.focusDistanceDiopters)
        } else {
            optionsBuilder
                .setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        }

        c2Control.setCaptureRequestOptions(optionsBuilder.build())
    }

    suspend fun captureMultiFrameBurst(
        frameCount: Int,
        evOffsets: List<Int>
    ): List<ImageProxy> {
        val capture = imageCapture ?: return emptyList()
        val cam = activeCamera ?: return emptyList()
        val frames = mutableListOf<ImageProxy>()

        for (i in 0 until frameCount) {
            val ev = evOffsets.getOrElse(i % evOffsets.size) { 0 }
            cam.cameraControl.setExposureCompensationIndex(ev)
            val deferred = CompletableDeferred<ImageProxy>()
            capture.takePicture(
                captureExecutor,
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        deferred.complete(image)
                    }

                    override fun onError(exception: ImageCaptureException) {
                        deferred.completeExceptionally(exception)
                    }
                }
            )
            runCatching { deferred.await() }.onSuccess { frames.add(it) }
        }
        cam.cameraControl.setExposureCompensationIndex(0)
        return frames
    }

    suspend fun captureSingleRawFrame(): ImageProxy? {
        val rawCap = rawImageCapture ?: return null
        val deferred = CompletableDeferred<ImageProxy?>()
        rawCap.takePicture(
            captureExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    deferred.complete(image)
                }

                override fun onError(exception: ImageCaptureException) {
                    deferred.complete(null)
                }
            }
        )
        return deferred.await()
    }

    fun release() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && thermalListener != null) {
            val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
            powerManager.removeThermalStatusChangedListener(
                thermalListener as PowerManager.OnThermalStatusChangedListener
            )
        }
        analysisExecutor.shutdown()
        captureExecutor.shutdown()
    }
}
