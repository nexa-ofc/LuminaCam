package com.luminacam.processing

import kotlin.math.abs

object DocumentQuadDetector {

    fun detectDocumentBounds(yBytes: ByteArray, width: Int, height: Int): FloatArray {
        val marginX = (width * 0.08f).toInt()
        val marginY = (height * 0.08f).toInt()

        var bestTop = marginY
        var bestBottom = height - marginY
        var bestLeft = marginX
        var bestRight = width - marginX

        var maxTopGrad = 0L
        var maxBottomGrad = 0L
        var maxLeftGrad = 0L
        var maxRightGrad = 0L

        for (y in marginY until height / 2 step 2) {
            var rowGrad = 0L
            for (x in marginX until width - marginX step 4) {
                val up = yBytes[(y - 2) * width + x].toInt() and 0xFF
                val dn = yBytes[(y + 2) * width + x].toInt() and 0xFF
                rowGrad += abs(dn - up)
            }
            if (rowGrad > maxTopGrad) {
                maxTopGrad = rowGrad
                bestTop = y
            }
        }

        for (y in height / 2 until height - marginY step 2) {
            var rowGrad = 0L
            for (x in marginX until width - marginX step 4) {
                val up = yBytes[(y - 2) * width + x].toInt() and 0xFF
                val dn = yBytes[(y + 2) * width + x].toInt() and 0xFF
                rowGrad += abs(up - dn)
            }
            if (rowGrad > maxBottomGrad) {
                maxBottomGrad = rowGrad
                bestBottom = y
            }
        }

        for (x in marginX until width / 2 step 2) {
            var colGrad = 0L
            for (y in bestTop until bestBottom step 4) {
                val lf = yBytes[y * width + (x - 2)].toInt() and 0xFF
                val rt = yBytes[y * width + (x + 2)].toInt() and 0xFF
                colGrad += abs(rt - lf)
            }
            if (colGrad > maxLeftGrad) {
                maxLeftGrad = colGrad
                bestLeft = x
            }
        }

        for (x in width / 2 until width - marginX step 2) {
            var colGrad = 0L
            for (y in bestTop until bestBottom step 4) {
                val lf = yBytes[y * width + (x - 2)].toInt() and 0xFF
                val rt = yBytes[y * width + (x + 2)].toInt() and 0xFF
                colGrad += abs(lf - rt)
            }
            if (colGrad > maxRightGrad) {
                maxRightGrad = colGrad
                bestRight = x
            }
        }

        val l = (bestLeft.toFloat() / width).coerceIn(0.05f, 0.45f)
        val r = (bestRight.toFloat() / width).coerceIn(0.55f, 0.95f)
        val t = (bestTop.toFloat() / height).coerceIn(0.05f, 0.45f)
        val b = (bestBottom.toFloat() / height).coerceIn(0.55f, 0.95f)

        return floatArrayOf(
            l, t,
            r, t,
            r, b,
            l, b
        )
    }
}
