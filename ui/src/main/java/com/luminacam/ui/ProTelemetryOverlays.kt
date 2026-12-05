package com.luminacam.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun LiveHistogramCard(
    bins: FloatArray,
    enableBlur: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .width(128.dp)
            .height(54.dp)
            .liquidGlass(shape = RoundedCornerShape(12.dp), enableHardwareBlur = enableBlur)
            .padding(6.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (bins.isEmpty()) return@Canvas
            val stepX = size.width / (bins.size - 1).coerceAtLeast(1)
            val path = Path().apply {
                moveTo(0f, size.height)
                bins.forEachIndexed { idx, value ->
                    val x = idx * stepX
                    val y = size.height * (1f - value.coerceIn(0f, 1f))
                    lineTo(x, y)
                }
                lineTo(size.width, size.height)
                close()
            }
            drawPath(path = path, color = Color.White.copy(alpha = 0.78f), style = Fill)
            drawLine(
                color = Color.White.copy(alpha = 0.25f),
                start = Offset(size.width * 0.5f, 0f),
                end = Offset(size.width * 0.5f, size.height),
                strokeWidth = 1.dp.toPx()
            )
        }
    }
}

@Composable
fun PeakingAndZebraViewfinderLayer(
    peakingBitmap: Bitmap?,
    zebraBitmap: Bitmap?,
    countdownSeconds: Int
) {
    Box(modifier = Modifier.fillMaxSize()) {
        peakingBitmap?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }
        zebraBitmap?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }
        if (countdownSeconds > 0) {
            Text(
                text = countdownSeconds.toString(),
                color = Color.White,
                fontSize = 84.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}
