package com.luminacam.ui

import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.luminacam.camera.CameraCaptureMode
import com.luminacam.camera.FlashControlMode
import com.luminacam.camera.ProManualParameters
import com.luminacam.camera.TimerDuration
import com.luminacam.processing.ColorScienceProfile
import kotlin.math.abs

data class FlagshipUiState(
    val activeMode: CameraCaptureMode = CameraCaptureMode.PHOTO,
    val currentZoom: Float = 1.0f,
    val opticalStops: List<Float> = listOf(0.5f, 1.0f, 2.0f, 5.0f),
    val proParams: ProManualParameters = ProManualParameters(),
    val colorProfile: ColorScienceProfile = ColorScienceProfile.NATURAL,
    val bokehFStop: Float = 2.8f,
    val focusPointNorm: Offset = Offset(0.5f, 0.5f),
    val isAeAfLocked: Boolean = false,
    val rollDegrees: Float = 0f,
    val showGrid: Boolean = true,
    val flashMode: FlashControlMode = FlashControlMode.AUTO,
    val timerDuration: TimerDuration = TimerDuration.OFF,
    val countdownRemaining: Int = 0,
    val isMotionPhotoEnabled: Boolean = true,
    val isHighRes50Mp: Boolean = false,
    val supportsHighRes50Mp: Boolean = false,
    val isRawDngEnabled: Boolean = false,
    val supportsRawDng: Boolean = false,
    val isMacroActive: Boolean = false,
    val isRecordingVideo: Boolean = false,
    val recordingElapsedSec: Int = 0,
    val panoramaStripsCaptured: Int = 0,
    val documentQuadNorm: FloatArray = floatArrayOf(0.15f, 0.2f, 0.85f, 0.2f, 0.85f, 0.8f, 0.15f, 0.8f),
    val isProcessingInBackground: Boolean = false,
    val moonDetectedConfidence: Float = 0f,
    val detectedQrText: String? = null,
    val enableGlassBlur: Boolean = true,
    val isFoldableTabletop: Boolean = false
)

@Composable
fun FlagshipCameraScreen(
    uiState: FlagshipUiState,
    onPreviewViewReady: (PreviewView) -> Unit,
    onModeSelected: (CameraCaptureMode) -> Unit,
    onZoomSelected: (Float) -> Unit,
    onPinchZoom: (Float) -> Unit,
    onTapToFocus: (Offset, Boolean) -> Unit,
    onUnlockAeAf: () -> Unit,
    onShutterClick: () -> Unit,
    onFlipCamera: () -> Unit,
    onOpenGallery: () -> Unit,
    onProParamsChanged: (ProManualParameters) -> Unit,
    onBokehFStopChanged: (Float) -> Unit,
    onColorProfileChanged: (ColorScienceProfile) -> Unit,
    onCycleFlash: () -> Unit,
    onCycleTimer: () -> Unit,
    onToggleGrid: () -> Unit,
    onToggleMotionPhoto: () -> Unit,
    onToggleHighRes: () -> Unit,
    onToggleRawDng: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    var shutterPressed by remember { mutableStateOf(false) }

    val shutterScale by animateFloatAsState(
        targetValue = when {
            shutterPressed -> 0.84f
            uiState.isRecordingVideo -> 0.72f
            else -> 1.0f
        },
        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMediumLow),
        label = "shutterSpring"
    )

    val isVideoLikeMode = uiState.activeMode in setOf(
        CameraCaptureMode.VIDEO,
        CameraCaptureMode.CINEMATIC,
        CameraCaptureMode.SLOW_MO,
        CameraCaptureMode.TIME_LAPSE
    )

    val shutterColor by animateColorAsState(
        targetValue = when {
            isVideoLikeMode -> Color(0xFFEF4444)
            uiState.activeMode == CameraCaptureMode.MOON -> Color(0xFFFACC15)
            else -> Color.White
        },
        animationSpec = tween(220),
        label = "shutterColor"
    )

    val pulseTransition = rememberInfiniteTransition(label = "recPulse")
    val recAlpha by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(tween(650), RepeatMode.Reverse),
        label = "recAlpha"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .systemBarsPadding()
    ) {
        AndroidView(
            factory = { ctx ->
                PreviewView(ctx).apply {
                    implementationMode = PreviewView.ImplementationMode.PERFORMANCE
                    scaleType = PreviewView.ScaleType.FIT_CENTER
                    val scaleDetector = ScaleGestureDetector(
                        ctx,
                        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                            override fun onScale(detector: ScaleGestureDetector): Boolean {
                                onPinchZoom(detector.scaleFactor)
                                return true
                            }
                        }
                    )
                    var downTime = 0L
                    setOnTouchListener { _, event ->
                        scaleDetector.onTouchEvent(event)
                        when (event.action) {
                            MotionEvent.ACTION_DOWN -> downTime = System.currentTimeMillis()
                            MotionEvent.ACTION_UP -> {
                                if (!scaleDetector.isInProgress) {
                                    val isLongPress = (System.currentTimeMillis() - downTime) > 480L
                                    val norm = Offset(
                                        (event.x / width.coerceAtLeast(1)).coerceIn(0f, 1f),
                                        (event.y / height.coerceAtLeast(1)).coerceIn(0f, 1f)
                                    )
                                    onTapToFocus(norm, isLongPress)
                                }
                            }
                        }
                        true
                    }
                    onPreviewViewReady(this)
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        Canvas(modifier = Modifier.fillMaxSize()) {
            if (uiState.showGrid) {
                val thirdW = size.width / 3f
                val thirdH = size.height / 3f
                val gridColor = Color.White.copy(alpha = 0.20f)
                drawLine(gridColor, Offset(thirdW, 0f), Offset(thirdW, size.height), 1.dp.toPx())
                drawLine(gridColor, Offset(thirdW * 2, 0f), Offset(thirdW * 2, size.height), 1.dp.toPx())
                drawLine(gridColor, Offset(0f, thirdH), Offset(size.width, thirdH), 1.dp.toPx())
                drawLine(gridColor, Offset(0f, thirdH * 2), Offset(size.width, thirdH * 2), 1.dp.toPx())
            }

            val isLevel = abs(uiState.rollDegrees) < 1.1f
            val levelColor = if (isLevel) Color(0xFF4ADE80) else Color.White.copy(alpha = 0.6f)
            val center = Offset(size.width / 2f, size.height / 2f)
            drawLine(
                color = levelColor,
                start = Offset(center.x - 34.dp.toPx(), center.y),
                end = Offset(center.x + 34.dp.toPx(), center.y),
                strokeWidth = 2.dp.toPx()
            )

            if (uiState.activeMode == CameraCaptureMode.DOCUMENT && uiState.documentQuadNorm.size == 8) {
                val q = uiState.documentQuadNorm
                val docPath = Path().apply {
                    moveTo(q[0] * size.width, q[1] * size.height)
                    lineTo(q[2] * size.width, q[3] * size.height)
                    lineTo(q[4] * size.width, q[5] * size.height)
                    lineTo(q[6] * size.width, q[7] * size.height)
                    close()
                }
                drawPath(docPath, color = Color(0xFF38BDF8), style = Stroke(width = 2.5.dp.toPx()))
            }

            if (uiState.activeMode == CameraCaptureMode.PANORAMA) {
                drawLine(
                    color = Color(0xFFFACC15),
                    start = Offset(24.dp.toPx(), center.y),
                    end = Offset(size.width - 24.dp.toPx(), center.y),
                    strokeWidth = 2.dp.toPx()
                )
            }

            val focusPx = Offset(uiState.focusPointNorm.x * size.width, uiState.focusPointNorm.y * size.height)
            val reticleColor = if (uiState.isAeAfLocked) Color(0xFFF59E0B) else Color(0xFFFACC15)
            drawCircle(
                color = reticleColor,
                radius = 28.dp.toPx(),
                center = focusPx,
                style = Stroke(width = if (uiState.isAeAfLocked) 3.dp.toPx() else 2.dp.toPx())
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .liquidGlass(enableHardwareBlur = uiState.enableGlassBlur)
                .padding(horizontal = 14.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onCycleFlash, modifier = Modifier.size(30.dp)) {
                val icon = when (uiState.flashMode) {
                    FlashControlMode.OFF -> Icons.Rounded.FlashOff
                    FlashControlMode.AUTO -> Icons.Rounded.FlashAuto
                    FlashControlMode.ON -> Icons.Rounded.FlashOn
                    FlashControlMode.TORCH -> Icons.Rounded.Highlight
                }
                Icon(
                    imageVector = icon,
                    contentDescription = "Kontrol Flash",
                    tint = if (uiState.flashMode == FlashControlMode.OFF) Color.White else Color(0xFFFACC15)
                )
            }

            IconButton(onClick = onToggleMotionPhoto, modifier = Modifier.size(30.dp)) {
                Icon(
                    imageVector = Icons.Rounded.MotionPhotosOn,
                    contentDescription = "Foto Live",
                    tint = if (uiState.isMotionPhotoEnabled) Color(0xFFFACC15) else Color.White.copy(alpha = 0.6f)
                )
            }

            Text(
                text = if (uiState.timerDuration == TimerDuration.OFF) "⏱" else uiState.timerDuration.label,
                color = if (uiState.timerDuration == TimerDuration.OFF) Color.White else Color(0xFFFACC15),
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.clickable { onCycleTimer() }
            )

            if (uiState.supportsHighRes50Mp) {
                Text(
                    text = if (uiState.isHighRes50Mp) "50MP" else "12MP",
                    color = if (uiState.isHighRes50Mp) Color(0xFFFACC15) else Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable { onToggleHighRes() }
                )
            }

            if (uiState.supportsRawDng) {
                Text(
                    text = "RAW",
                    color = if (uiState.isRawDngEnabled) Color(0xFFFACC15) else Color.White.copy(alpha = 0.65f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clickable { onToggleRawDng() }
                )
            }

            Text(
                text = uiState.colorProfile.name,
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable {
                    val next = ColorScienceProfile.entries[(uiState.colorProfile.ordinal + 1) % ColorScienceProfile.entries.size]
                    onColorProfileChanged(next)
                }
            )

            IconButton(onClick = onToggleGrid, modifier = Modifier.size(28.dp)) {
                Icon(
                    imageVector = Icons.Rounded.GridOn,
                    contentDescription = "Grid Komposisi",
                    tint = if (uiState.showGrid) Color(0xFFFACC15) else Color.White.copy(alpha = 0.5f)
                )
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 64.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (uiState.isRecordingVideo) {
                val mins = uiState.recordingElapsedSec / 60
                val secs = uiState.recordingElapsedSec % 60
                Row(
                    modifier = Modifier
                        .liquidGlass(enableHardwareBlur = uiState.enableGlassBlur)
                        .padding(horizontal = 14.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .background(Color(0xFFEF4444).copy(alpha = recAlpha), CircleShape)
                    )
                    Text(
                        text = String.format("%02d:%02d", mins, secs),
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            AnimatedVisibility(
                visible = uiState.isAeAfLocked,
                enter = fadeIn() + scaleIn(),
                exit = fadeOut() + scaleOut()
            ) {
                Row(
                    modifier = Modifier
                        .liquidGlass(enableHardwareBlur = uiState.enableGlassBlur)
                        .clickable { onUnlockAeAf() }
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Rounded.Lock, contentDescription = null, tint = Color(0xFFF59E0B), modifier = Modifier.size(14.dp))
                    Text("AE/AF TERKUNCI (Ketuk untuk lepas)", color = Color(0xFFF59E0B), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }

            if (uiState.isMacroActive) {
                Row(
                    modifier = Modifier
                        .liquidGlass(enableHardwareBlur = uiState.enableGlassBlur)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Rounded.LocalFlorist, contentDescription = null, tint = Color(0xFF4ADE80), modifier = Modifier.size(14.dp))
                    Text("Makro Otomatis", color = Color.White, fontSize = 11.sp)
                }
            }

            if (uiState.activeMode == CameraCaptureMode.PANORAMA) {
                Text(
                    text = "Panorama: ${uiState.panoramaStripsCaptured}/6 strip • Tekan shutter untuk tambah/selesai",
                    color = Color.White,
                    fontSize = 11.sp,
                    modifier = Modifier
                        .liquidGlass(enableHardwareBlur = uiState.enableGlassBlur)
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }

            AnimatedVisibility(visible = uiState.moonDetectedConfidence > 0.52f && uiState.activeMode != CameraCaptureMode.MOON) {
                Row(
                    modifier = Modifier
                        .liquidGlass(enableHardwareBlur = uiState.enableGlassBlur)
                        .clickable { onModeSelected(CameraCaptureMode.MOON) }
                        .padding(horizontal = 14.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Rounded.Brightness2, contentDescription = null, tint = Color(0xFFFACC15), modifier = Modifier.size(15.dp))
                    Text("Bulan Terdeteksi • Aktifkan Mode Bulan", color = Color.White, fontSize = 11.sp)
                }
            }

            uiState.detectedQrText?.let { qr ->
                Row(
                    modifier = Modifier
                        .liquidGlass(enableHardwareBlur = uiState.enableGlassBlur)
                        .padding(horizontal = 14.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, tint = Color(0xFF4ADE80), modifier = Modifier.size(15.dp))
                    Text(qr.take(40), color = Color.White, fontSize = 11.sp)
                }
            }
        }

        if (uiState.countdownRemaining > 0) {
            Text(
                text = uiState.countdownRemaining.toString(),
                color = Color.White,
                fontSize = 88.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(bottom = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (uiState.activeMode == CameraCaptureMode.CINEMATIC || uiState.activeMode == CameraCaptureMode.PORTRAIT) {
                Row(
                    modifier = Modifier
                        .padding(horizontal = 24.dp)
                        .liquidGlass(enableHardwareBlur = uiState.enableGlassBlur)
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "f/${String.format("%.1f", uiState.bokehFStop)}",
                        color = Color(0xFFFACC15),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Slider(
                        value = uiState.bokehFStop,
                        onValueChange = onBokehFStopChanged,
                        valueRange = 1.4f..16.0f,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 12.dp)
                    )
                }
            }

            if (uiState.activeMode == CameraCaptureMode.PRO) {
                FlagshipProDeck(
                    params = uiState.proParams,
                    enableBlur = uiState.enableGlassBlur,
                    onParamsChanged = onProParamsChanged
                )
            }

            Row(
                modifier = Modifier
                    .liquidGlass(shape = CircleShape, enableHardwareBlur = uiState.enableGlassBlur)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val stops = (uiState.opticalStops + listOf(10f, 30f, 60f)).distinct().sorted()
                stops.forEach { stop ->
                    val isSelected = abs(uiState.currentZoom - stop) < 0.25f
                    val pillScale by animateFloatAsState(
                        targetValue = if (isSelected) 1.08f else 0.96f,
                        animationSpec = spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMedium),
                        label = "zoomStopScale"
                    )
                    Box(
                        modifier = Modifier
                            .scale(pillScale)
                            .size(34.dp)
                            .background(
                                color = if (isSelected) Color(0xFFFACC15) else Color.Transparent,
                                shape = CircleShape
                            )
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onZoomSelected(stop)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (stop < 1f) "${stop}x" else "${stop.toInt()}x",
                            color = if (isSelected) Color.Black else Color.White,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                CameraCaptureMode.entries.forEach { mode ->
                    val selected = mode == uiState.activeMode
                    Text(
                        text = mode.name.replace('_', ' '),
                        color = if (selected) Color(0xFFFACC15) else Color.White.copy(alpha = 0.72f),
                        fontSize = 13.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onModeSelected(mode)
                        }
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 32.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .liquidGlass(shape = CircleShape, enableHardwareBlur = uiState.enableGlassBlur)
                        .clickable { onOpenGallery() },
                    contentAlignment = Alignment.Center
                ) {
                    if (uiState.isProcessingInBackground) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(26.dp),
                            color = Color(0xFFFACC15),
                            strokeWidth = 2.5.dp
                        )
                    } else {
                        Icon(Icons.Rounded.PhotoLibrary, contentDescription = "Buka Galeri", tint = Color.White)
                    }
                }

                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .background(Color.White.copy(alpha = 0.25f), CircleShape)
                        .padding(6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .scale(shutterScale)
                            .background(
                                color = shutterColor,
                                shape = if (uiState.isRecordingVideo) RoundedCornerShape(14.dp) else CircleShape
                            )
                            .semantics { contentDescription = "Tombol Shutter Utama" }
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onPress = {
                                        shutterPressed = true
                                        tryAwaitRelease()
                                        shutterPressed = false
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onShutterClick()
                                    }
                                )
                            }
                    )
                }

                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .liquidGlass(shape = CircleShape, enableHardwareBlur = uiState.enableGlassBlur)
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onFlipCamera()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Rounded.FlipCameraAndroid, contentDescription = "Balik Kamera", tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun FlagshipProDeck(
    params: ProManualParameters,
    enableBlur: Boolean,
    onParamsChanged: (ProManualParameters) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .liquidGlass(shape = RoundedCornerShape(18.dp), enableHardwareBlur = enableBlur)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("ISO ${params.iso}", color = Color.White, fontSize = 11.sp, modifier = Modifier.width(68.dp))
            Slider(
                value = params.iso.toFloat(),
                onValueChange = { onParamsChanged(params.copy(isManualMode = true, iso = it.toInt())) },
                valueRange = 50f..3200f,
                modifier = Modifier.weight(1f)
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val shutterRecip = (1_000_000_000L / params.shutterSpeedNs.coerceAtLeast(1L)).coerceAtLeast(1L)
            Text("1/${shutterRecip}s", color = Color.White, fontSize = 11.sp, modifier = Modifier.width(68.dp))
            Slider(
                value = shutterRecip.toFloat(),
                onValueChange = {
                    val ns = 1_000_000_000L / it.toLong().coerceAtLeast(1L)
                    onParamsChanged(params.copy(isManualMode = true, shutterSpeedNs = ns))
                },
                valueRange = 4f..4000f,
                modifier = Modifier.weight(1f)
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (params.isManualFocus) "MF ${String.format("%.1f", params.focusDistanceDiopters)}D" else "AF Auto",
                color = if (params.isManualFocus) Color(0xFFFACC15) else Color.White,
                fontSize = 11.sp,
                modifier = Modifier
                    .width(68.dp)
                    .clickable { onParamsChanged(params.copy(isManualFocus = !params.isManualFocus)) }
            )
            Slider(
                value = params.focusDistanceDiopters,
                onValueChange = { onParamsChanged(params.copy(isManualFocus = true, focusDistanceDiopters = it)) },
                valueRange = 0f..10f,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
