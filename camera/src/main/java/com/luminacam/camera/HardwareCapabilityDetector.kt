package com.luminacam.camera

import android.app.ActivityManager
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.util.Range
import android.util.Size
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
import androidx.camera.lifecycle.ProcessCameraProvider
import kotlin.math.atan

enum class DevicePerformanceTier { LOW, MID, HIGH }

data class PhysicalLensInfo(
    val cameraId: String,
    val focalLengthMm: Float,
    val equivalentZoomRatio: Float,
    val maxResolution: Size,
    val supportsRaw: Boolean,
    val supportsOis: Boolean
)

data class CameraHardwareProfile(
    val logicalCameraId: String,
    val physicalLenses: List<PhysicalLensInfo>,
    val zoomRange: Range<Float>,
    val supportsRawDng: Boolean,
    val supportsHighRes50Mp: Boolean,
    val highResSize: Size?,
    val isoRange: Range<Int>,
    val exposureTimeRangeNs: Range<Long>,
    val minFocusDistanceDiopters: Float,
    val supportsVendorHdrExtension: Boolean,
    val supportsVendorNightExtension: Boolean,
    val supportsVendorBokehExtension: Boolean,
    val supportsHdr10Video: Boolean,
    val performanceTier: DevicePerformanceTier
)

@OptIn(ExperimentalCamera2Interop::class)
class HardwareCapabilityDetector(private val context: Context) {

    fun detectProfile(
        cameraProvider: ProcessCameraProvider,
        extensionsManager: ExtensionsManager,
        lensFacing: Int = CameraSelector.LENS_FACING_BACK
    ): CameraHardwareProfile {
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()

        val cameraInfo = cameraProvider.availableCameraInfos.firstOrNull {
            selector.filter(listOf(it)).isNotEmpty()
        } ?: throw IllegalStateException("Kamera dengan arah lensa $lensFacing tidak ditemukan.")

        val c2Info = Camera2CameraInfo.from(cameraInfo)
        val logicalId = c2Info.cameraId
        val chars = cameraManager.getCameraCharacteristics(logicalId)

        val capabilities = chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
        val supportsRaw = capabilities.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW)
        val isLogicalMultiCam = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            capabilities.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA)

        val zoomRange = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) ?: Range(1.0f, 8.0f)
        } else {
            val maxDigital = chars.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 8.0f
            Range(1.0f, maxDigital)
        }

        val physicalLenses = mutableListOf<PhysicalLensInfo>()
        val mainFocal = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: 4.7f
        val mainSensorWidth = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: 6.4f
        val mainFov = 2.0 * atan((mainSensorWidth / (2.0 * mainFocal)))

        if (isLogicalMultiCam && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            for (physId in chars.physicalCameraIds) {
                val pChars = cameraManager.getCameraCharacteristics(physId)
                val pFocal = pChars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: continue
                val pSensorW = pChars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width ?: mainSensorWidth
                val pFov = 2.0 * atan((pSensorW / (2.0 * pFocal)))
                val eqZoom = (mainFov / pFov).toFloat().coerceIn(0.4f, 15.0f)

                val pMap = pChars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                val maxJpeg = pMap?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width * it.height } ?: Size(4000, 3000)
                val pCaps = pChars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: IntArray(0)
                val pOis = pChars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.contains(
                    CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_ON
                ) == true

                physicalLenses += PhysicalLensInfo(
                    cameraId = physId,
                    focalLengthMm = pFocal,
                    equivalentZoomRatio = (Math.round(eqZoom * 10f) / 10f),
                    maxResolution = maxJpeg,
                    supportsRaw = pCaps.contains(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW),
                    supportsOis = pOis
                )
            }
        }

        if (physicalLenses.isEmpty()) {
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val maxSize = map?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width * it.height } ?: Size(4000, 3000)
            val ois = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.contains(
                CameraCharacteristics.LENS_OPTICAL_STABILIZATION_MODE_ON
            ) == true
            physicalLenses += PhysicalLensInfo(logicalId, mainFocal, 1.0f, maxSize, supportsRaw, ois)
        }

        val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val allSizes = streamMap?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
        val maxSensorSize = allSizes.maxByOrNull { it.width.toLong() * it.height.toLong() }
        val isHighRes = (maxSensorSize?.let { it.width.toLong() * it.height.toLong() } ?: 0L) >= 32_000_000L

        val dynamicRangeProfiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            chars.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)?.supportedProfiles.orEmpty()
        } else emptySet()

        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo().also { activityManager.getMemoryInfo(it) }
        val totalRamGb = memInfo.totalMem / (1024L * 1024L * 1024L)
        val tier = when {
            activityManager.isLowRamDevice || totalRamGb <= 4L || Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> DevicePerformanceTier.LOW
            totalRamGb >= 8L && supportsRaw -> DevicePerformanceTier.HIGH
            else -> DevicePerformanceTier.MID
        }

        return CameraHardwareProfile(
            logicalCameraId = logicalId,
            physicalLenses = physicalLenses.sortedBy { it.equivalentZoomRatio },
            zoomRange = Range(zoomRange.lower.coerceAtMost(0.5f), maxOf(zoomRange.upper, 60.0f)),
            supportsRawDng = supportsRaw,
            supportsHighRes50Mp = isHighRes,
            highResSize = if (isHighRes) maxSensorSize else null,
            isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE) ?: Range(50, 6400),
            exposureTimeRangeNs = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE) ?: Range(100_000L, 1_000_000_000L),
            minFocusDistanceDiopters = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 10f,
            supportsVendorHdrExtension = extensionsManager.isExtensionAvailable(selector, ExtensionMode.HDR),
            supportsVendorNightExtension = extensionsManager.isExtensionAvailable(selector, ExtensionMode.NIGHT),
            supportsVendorBokehExtension = extensionsManager.isExtensionAvailable(selector, ExtensionMode.BOKEH),
            supportsHdr10Video = dynamicRangeProfiles.isNotEmpty(),
            performanceTier = tier
        )
    }
}
