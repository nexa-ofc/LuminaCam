package com.luminacam.app

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.luminacam.processing.ColorScienceProfile
import com.luminacam.processing.OpenGlComputeIspEngine
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.system.measureTimeMillis

@RunWith(AndroidJUnit4::class)
class GpuIspBenchmarkTest {

    @Test
    fun gpuComputeIsp_processesFullHdFrameUnder500ms() {
        val engine = OpenGlComputeIspEngine().apply { initialize() }
        val testInput = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(120, 145, 170))
        }
        val testDepth = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.rgb(80, 80, 80))
        }

        val elapsedMs = measureTimeMillis {
            val out = engine.processPhotoGpu(
                inputBitmap = testInput,
                depthBitmap = testDepth,
                skinMaskBitmap = null,
                profile = ColorScienceProfile.CINEMATIC,
                denoiseStrength = 1.0f,
                sharpenStrength = 0.7f,
                bokehFStop = 2.0f,
                focusPointX = 0.5f,
                focusPointY = 0.5f
            )
            out.recycle()
        }

        testInput.recycle()
        testDepth.recycle()
        engine.release()

        assertTrue("Latensi GPU ISP ($elapsedMs ms) harus efisien", elapsedMs < 500L)
    }
}
