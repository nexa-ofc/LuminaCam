package com.luminacam.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import com.luminacam.camera.CameraCaptureMode
import com.luminacam.gallery.InternalGalleryScreen
import com.luminacam.ui.FlagshipCameraScreen
import com.luminacam.ui.LiveHistogramCard
import com.luminacam.ui.PeakingAndZebraViewfinderLayer
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val viewModel: CameraViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        lifecycleScope.launch {
            WindowInfoTracker.getOrCreate(this@MainActivity)
                .windowLayoutInfo(this@MainActivity)
                .collect { layoutInfo ->
                    val foldingFeature = layoutInfo.displayFeatures.filterIsInstance<FoldingFeature>().firstOrNull()
                    val isTabletop = foldingFeature?.state == FoldingFeature.State.HALF_OPENED &&
                        foldingFeature.orientation == FoldingFeature.Orientation.HORIZONTAL
                    viewModel.setFoldableTabletop(isTabletop)
                }
        }

        val requiredPermissions = buildList {
            add(Manifest.permission.CAMERA)
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.READ_MEDIA_IMAGES)
                add(Manifest.permission.READ_MEDIA_VIDEO)
            }
        }.toTypedArray()

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                var hasPermissions by remember {
                    mutableStateOf(
                        requiredPermissions.all {
                            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
                        }
                    )
                }

                val launcher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions()
                ) { grants ->
                    hasPermissions = grants.values.all { it }
                }

                LaunchedEffect(Unit) {
                    if (!hasPermissions) launcher.launch(requiredPermissions)
                }

                if (!hasPermissions) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text("LuminaCam membutuhkan izin Kamera, Mikrofon, & Galeri.", color = Color.White)
                            Button(onClick = { launcher.launch(requiredPermissions) }) {
                                Text("Izinkan Akses")
                            }
                        }
                    }
                } else {
                    val uiState by viewModel.uiState.collectAsState()
                    val proTelemetry by viewModel.proTelemetry.collectAsState()
                    val isGalleryOpen by viewModel.isGalleryOpen.collectAsState()

                    if (isGalleryOpen) {
                        InternalGalleryScreen(
                            cropEditor = viewModel.cropEditor,
                            onCloseGallery = { viewModel.openGallery(false) }
                        )
                    } else {
                        Box(modifier = Modifier.fillMaxSize()) {
                            FlagshipCameraScreen(
                                uiState = uiState,
                                onPreviewViewReady = { previewView ->
                                    viewModel.bindCamera(this@MainActivity, previewView)
                                },
                                onModeSelected = viewModel::selectMode,
                                onZoomSelected = viewModel::setZoom,
                                onPinchZoom = viewModel::pinchZoom,
                                onTapToFocus = viewModel::tapToFocus,
                                onUnlockAeAf = viewModel::unlockAeAf,
                                onShutterClick = viewModel::triggerCapture,
                                onFlipCamera = viewModel::flipCamera,
                                onOpenGallery = { viewModel.openGallery(true) },
                                onProParamsChanged = viewModel::updateProParams,
                                onBokehFStopChanged = viewModel::setBokehFStop,
                                onColorProfileChanged = viewModel::setColorProfile,
                                onCycleFlash = viewModel::cycleFlashMode,
                                onCycleTimer = viewModel::cycleTimerDuration,
                                onToggleGrid = viewModel::toggleGrid,
                                onToggleMotionPhoto = viewModel::toggleMotionPhoto,
                                onToggleHighRes = viewModel::toggleHighRes50Mp,
                                onToggleRawDng = viewModel::toggleRawDng
                            )

                            if (uiState.activeMode == CameraCaptureMode.PRO) {
                                proTelemetry?.let { telemetry ->
                                    PeakingAndZebraViewfinderLayer(
                                        peakingBitmap = telemetry.focusPeakingOverlay,
                                        zebraBitmap = telemetry.zebraOverlay,
                                        countdownSeconds = 0
                                    )
                                    LiveHistogramCard(
                                        bins = telemetry.lumaHistogram,
                                        enableBlur = uiState.enableGlassBlur,
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(top = 68.dp, end = 16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (!viewModel.isGalleryOpen.value) {
                viewModel.triggerCapture()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }
}
