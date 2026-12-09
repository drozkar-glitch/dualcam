package cz.mares.dualcam

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

enum class PipShapeType(
    val labelCz: String,
    val baseWidthDp: Float,
    val baseHeightDp: Float,
    val cornerRadiusDp: Float
) {
    ROUNDED_RECT("Zaoblený obdélník", 136f, 188f, 24f),
    CIRCLE("Kruh", 156f, 156f, 78f),
    HEART("Srdce", 160f, 160f, 0f);

    fun next(): PipShapeType {
        val all = entries
        return all[(ordinal + 1) % all.size]
    }

    fun toComposeShape(scaledCornerDp: Dp = cornerRadiusDp.dp): Shape = when (this) {
        ROUNDED_RECT -> RoundedCornerShape(scaledCornerDp)
        CIRCLE -> CircleShape
        HEART -> HeartShape
    }
}

enum class CameraRunMode(val badgeCz: String) {
    INITIALIZING("Spouštění kamer"),
    CONCURRENT_DUAL("Duální režim"),
    SEQUENTIAL_FALLBACK("Sekvenční režim"),
    SIMULATED_PREVIEW("Ukázkový náhled"),
    UNAVAILABLE("Kamera nedostupná")
}

data class PipPlacementSpec(
    val shape: PipShapeType,
    val isPortrait: Boolean,
    val targetAspectRatio: Float,
    val pipLeftFraction: Float,
    val pipTopFraction: Float,
    val pipWidthFraction: Float,
    val pipHeightFraction: Float,
    val cornerRadiusFractionOfPipW: Float
)

data class CaptureOutcome(
    val success: Boolean,
    val message: String
)

fun buildHeartComposePath(width: Float, height: Float): Path {
    return Path().apply {
        val w = width
        val h = height
        moveTo(w * 0.50f, h * 0.22f)
        cubicTo(w * 0.65f, 0.0f, w * 1.00f, h * 0.04f, w * 1.00f, h * 0.38f)
        cubicTo(w * 1.00f, h * 0.68f, w * 0.68f, h * 0.86f, w * 0.50f, h * 0.98f)
        cubicTo(w * 0.32f, h * 0.86f, 0.0f, h * 0.68f, 0.0f, h * 0.38f)
        cubicTo(0.0f, h * 0.04f, w * 0.35f, 0.0f, w * 0.50f, h * 0.22f)
        close()
    }
}

object HeartShape : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density
    ): Outline {
        return Outline.Generic(buildHeartComposePath(size.width, size.height))
    }
}
