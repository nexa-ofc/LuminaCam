package com.luminacam.camera

import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.camera.core.Camera
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

class SmoothZoomController(
    private val hardwareZoomRange: ClosedFloatingPointRange<Float>,
    private val opticalStops: List<Float>,
    private val onDigitalSuperResRequested: (digitalRatio: Float) -> Unit,
    private val onHighZoomStabilizationChanged: (active: Boolean) -> Unit
) : Choreographer.FrameCallback {

    private var camera: Camera? = null
    private var hapticView: View? = null

    private val _currentZoom = MutableStateFlow(1.0f)
    val currentZoom: StateFlow<Float> = _currentZoom.asStateFlow()

    private val _targetZoom = MutableStateFlow(1.0f)
    val targetZoom: StateFlow<Float> = _targetZoom.asStateFlow()

    private var velocity = 0f
    private var lastFrameTimeNanos = 0L
    private var isAnimating = false
    private var lastHapticStop = 1.0f

    private val stiffness = 260f
    private val damping = 32f

    fun attachCamera(camera: Camera, hapticAnchorView: View?) {
        this.camera = camera
        this.hapticView = hapticAnchorView
        applyZoomImmediate(_currentZoom.value)
    }

    fun setTargetZoom(requestedZoom: Float, snapToOpticalDetent: Boolean = true) {
        val clamped = requestedZoom.coerceIn(0.5f, 60.0f)
        val snapped = if (snapToOpticalDetent) {
            opticalStops.firstOrNull { abs(it - clamped) < 0.04f } ?: clamped
        } else clamped

        opticalStops.forEach { stop ->
            if ((lastHapticStop < stop && snapped >= stop) || (lastHapticStop > stop && snapped <= stop)) {
                hapticView?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                lastHapticStop = stop
            }
        }

        _targetZoom.value = snapped
        if (!isAnimating) {
            isAnimating = true
            lastFrameTimeNanos = 0L
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun onPinchScale(scaleFactor: Float) {
        setTargetZoom(_targetZoom.value * scaleFactor, snapToOpticalDetent = false)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (lastFrameTimeNanos == 0L) {
            lastFrameTimeNanos = frameTimeNanos
            Choreographer.getInstance().postFrameCallback(this)
            return
        }

        val dt = ((frameTimeNanos - lastFrameTimeNanos) / 1_000_000_000f).coerceIn(0.001f, 0.033f)
        lastFrameTimeNanos = frameTimeNanos

        val current = _currentZoom.value
        val target = _targetZoom.value
        val displacement = target - current

        if (abs(displacement) < 0.002f && abs(velocity) < 0.005f) {
            applyZoomImmediate(target)
            velocity = 0f
            isAnimating = false
            return
        }

        val force = stiffness * displacement - damping * velocity
        velocity += force * dt
        val nextZoom = (current + velocity * dt).coerceIn(0.5f, 60.0f)

        applyZoomImmediate(nextZoom)
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun applyZoomImmediate(totalZoom: Float) {
        _currentZoom.value = totalZoom

        val maxHardwareZoom = hardwareZoomRange.endInclusive.coerceAtMost(10.0f)
        val hardwareZoom = totalZoom.coerceIn(hardwareZoomRange.start, maxHardwareZoom)
        val digitalSuperResFactor = (totalZoom / hardwareZoom).coerceAtLeast(1.0f)

        camera?.cameraControl?.setZoomRatio(hardwareZoom)
        onDigitalSuperResRequested(digitalSuperResFactor)
        onHighZoomStabilizationChanged(totalZoom >= 10.0f)
    }

    fun release() {
        isAnimating = false
        Choreographer.getInstance().removeFrameCallback(this)
        camera = null
        hapticView = null
    }
}
