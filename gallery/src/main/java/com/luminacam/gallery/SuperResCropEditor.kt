package com.luminacam.gallery

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import com.luminacam.ml.TileSuperResolutionEngine
import kotlin.math.max
import kotlin.math.roundToInt

enum class CropAspectPreset(val label: String, val ratio: Float?) {
    FREE("Bebas", null),
    SQUARE("1:1", 1.0f),
    FOUR_THREE("4:3", 4f / 3f),
    SIXTEEN_NINE("16:9", 16f / 9f),
    NINE_SIXTEEN("9:16", 9f / 16f)
}

class SuperResCropEditor(
    private val superResEngine: TileSuperResolutionEngine
) {
    fun applyCropAndSuperRes(
        source: Bitmap,
        normalizedCropRect: RectF,
        rotationDegrees: Float
    ): Bitmap {
        val rotated = if (rotationDegrees != 0f) {
            val matrix = Matrix().apply { postRotate(rotationDegrees) }
            Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        } else source

        val left = (normalizedCropRect.left.coerceIn(0f, 0.98f) * rotated.width).roundToInt()
        val top = (normalizedCropRect.top.coerceIn(0f, 0.98f) * rotated.height).roundToInt()
        val width = ((normalizedCropRect.width().coerceIn(0.02f, 1f)) * rotated.width)
            .roundToInt()
            .coerceAtMost(rotated.width - left)
            .coerceAtLeast(16)
        val height = ((normalizedCropRect.height().coerceIn(0.02f, 1f)) * rotated.height)
            .roundToInt()
            .coerceAtMost(rotated.height - top)
            .coerceAtLeast(16)

        val cropped = Bitmap.createBitmap(rotated, left, top, width, height)
        if (rotated !== source) rotated.recycle()

        val longestSide = max(cropped.width, cropped.height)
        return if (longestSide < 1600) {
            val scale = (2.0f).coerceAtMost(2400f / longestSide.toFloat())
            superResEngine.enhanceBitmap(cropped, targetScale = scale).also {
                cropped.recycle()
            }
        } else {
            cropped
        }
    }
}
