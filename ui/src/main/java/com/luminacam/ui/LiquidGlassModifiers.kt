package com.luminacam.ui

import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

fun Modifier.liquidGlass(
    shape: Shape = RoundedCornerShape(24.dp),
    enableHardwareBlur: Boolean = true,
    blurRadius: Dp = 18.dp,
    tintColor: Color = Color(0x52121418)
): Modifier = composed {
    val density = LocalDensity.current
    val radiusPx = with(density) { blurRadius.toPx() }
    val canBlur = enableHardwareBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val specularBorder = Brush.linearGradient(
        colors = listOf(
            Color.White.copy(alpha = 0.42f),
            Color.White.copy(alpha = 0.12f),
            Color.White.copy(alpha = 0.04f),
            Color.White.copy(alpha = 0.24f)
        )
    )

    this
        .shadow(elevation = 6.dp, shape = shape, ambientColor = Color.Black.copy(alpha = 0.35f))
        .clip(shape)
        .then(
            if (canBlur) {
                Modifier.graphicsLayer {
                    renderEffect = RenderEffect
                        .createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
                        .asComposeRenderEffect()
                }
            } else Modifier
        )
        .background(
            color = if (canBlur) tintColor else tintColor.copy(alpha = 0.82f),
            shape = shape
        )
        .border(width = 1.dp, brush = specularBorder, shape = shape)
}
