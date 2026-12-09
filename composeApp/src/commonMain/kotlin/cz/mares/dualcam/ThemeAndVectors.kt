package cz.mares.dualcam

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke

private val LightColors = lightColorScheme(
    primary = Color(0xFF3B5BDB),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDBE4FF),
    onPrimaryContainer = Color(0xFF0B1F66),
    secondary = Color(0xFF6741D9),
    onSecondary = Color(0xFFFFFFFF),
    background = Color(0xFFF1F4F9),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE2E8F0),
    onSurfaceVariant = Color(0xFF334155),
    outline = Color(0xFF94A3B8)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF748FFC),
    onPrimary = Color(0xFF081238),
    primaryContainer = Color(0xFF1E2B5E),
    onPrimaryContainer = Color(0xFFDBE4FF),
    secondary = Color(0xFFB197FC),
    onSecondary = Color(0xFF240B59),
    background = Color(0xFF090D16),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF131B2E),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF1E293B),
    onSurfaceVariant = Color(0xFFCBD5E1),
    outline = Color(0xFF475569)
)

@Composable
fun DualCamTheme(
    darkTheme: Boolean,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        content = content
    )
}

@Composable
fun ShapeVectorIcon(
    shape: PipShapeType,
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val strokeWidth = size.minDimension * 0.10f
        val pad = strokeWidth * 1.1f
        val w = size.width - pad * 2f
        val h = size.height - pad * 2f

        when (shape) {
            PipShapeType.ROUNDED_RECT -> {
                val rectW = w * 0.76f
                val rectH = h * 0.94f
                val topLeft = Offset((size.width - rectW) / 2f, (size.height - rectH) / 2f)
                drawRoundRect(
                    color = tint.copy(alpha = 0.18f),
                    topLeft = topLeft,
                    size = Size(rectW, rectH),
                    cornerRadius = CornerRadius(rectW * 0.28f, rectW * 0.28f)
                )
                drawRoundRect(
                    color = tint,
                    topLeft = topLeft,
                    size = Size(rectW, rectH),
                    cornerRadius = CornerRadius(rectW * 0.28f, rectW * 0.28f),
                    style = Stroke(width = strokeWidth)
                )
            }
            PipShapeType.CIRCLE -> {
                val radius = (minOf(w, h) * 0.45f)
                drawCircle(
                    color = tint.copy(alpha = 0.18f),
                    radius = radius,
                    center = center
                )
                drawCircle(
                    color = tint,
                    radius = radius,
                    center = center,
                    style = Stroke(width = strokeWidth)
                )
            }
            PipShapeType.HEART -> {
                val path = buildHeartComposePath(w, h)
                val shifted = Path().apply {
                    addPath(path, Offset(pad, pad))
                }
                drawPath(path = shifted, color = tint.copy(alpha = 0.22f))
                drawPath(path = shifted, color = tint, style = Stroke(width = strokeWidth))
            }
        }
    }
}

@Composable
fun GalleryVectorIcon(
    tint: Color,
    hasBadge: Boolean,
    badgeColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * 0.095f
        val pad = size.minDimension * 0.10f
        val frameW = size.width - pad * 2f
        val frameH = size.height - pad * 2f
        val topLeft = Offset(pad, pad)
        val corner = CornerRadius(frameW * 0.22f, frameW * 0.22f)

        drawRoundRect(
            color = tint.copy(alpha = 0.14f),
            topLeft = topLeft,
            size = Size(frameW, frameH),
            cornerRadius = corner
        )
        drawRoundRect(
            color = tint,
            topLeft = topLeft,
            size = Size(frameW, frameH),
            cornerRadius = corner,
            style = Stroke(width = stroke)
        )

        drawCircle(
            color = tint,
            radius = frameW * 0.11f,
            center = Offset(pad + frameW * 0.32f, pad + frameH * 0.34f)
        )

        val mountainPath = Path().apply {
            moveTo(pad + frameW * 0.14f, pad + frameH * 0.78f)
            lineTo(pad + frameW * 0.42f, pad + frameH * 0.52f)
            lineTo(pad + frameW * 0.60f, pad + frameH * 0.68f)
            lineTo(pad + frameW * 0.76f, pad + frameH * 0.55f)
            lineTo(pad + frameW * 0.88f, pad + frameH * 0.78f)
        }
        drawPath(
            path = mountainPath,
            color = tint,
            style = Stroke(
                width = stroke * 0.95f,
                cap = StrokeCap.Round,
                join = StrokeJoin.Round
            )
        )

        if (hasBadge) {
            val badgeCenter = Offset(size.width - pad * 0.75f, pad * 0.75f)
            drawCircle(
                color = badgeColor,
                radius = size.minDimension * 0.14f,
                center = badgeCenter
            )
        }
    }
}

@Composable
fun FocusReticleVector(
    tint: Color = Color(0xFFFFD43B),
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * 0.055f
        val arm = size.minDimension * 0.24f
        val pad = stroke
        val left = pad
        val top = pad
        val right = size.width - pad
        val bottom = size.height - pad

        // Rohové zaostřovací závorky
        drawLine(tint, Offset(left, top), Offset(left + arm, top), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(left, top), Offset(left, top + arm), strokeWidth = stroke, cap = StrokeCap.Round)

        drawLine(tint, Offset(right, top), Offset(right - arm, top), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(right, top), Offset(right, top + arm), strokeWidth = stroke, cap = StrokeCap.Round)

        drawLine(tint, Offset(left, bottom), Offset(left + arm, bottom), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(left, bottom), Offset(left, bottom - arm), strokeWidth = stroke, cap = StrokeCap.Round)

        drawLine(tint, Offset(right, bottom), Offset(right - arm, bottom), strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(right, bottom), Offset(right, bottom - arm), strokeWidth = stroke, cap = StrokeCap.Round)

        drawCircle(
            color = tint.copy(alpha = 0.55f),
            radius = size.minDimension * 0.16f,
            center = center,
            style = Stroke(width = stroke * 0.7f)
        )
        drawCircle(
            color = tint,
            radius = stroke * 0.85f,
            center = center
        )
    }
}

@Composable
fun ShareVectorIcon(
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * 0.095f
        val r = size.minDimension * 0.11f
        val leftNode = Offset(size.width * 0.24f, size.height * 0.50f)
        val topNode = Offset(size.width * 0.74f, size.height * 0.22f)
        val bottomNode = Offset(size.width * 0.74f, size.height * 0.78f)

        drawLine(tint, leftNode, topNode, strokeWidth = stroke, cap = StrokeCap.Round)
        drawLine(tint, leftNode, bottomNode, strokeWidth = stroke, cap = StrokeCap.Round)
        drawCircle(tint, radius = r, center = leftNode)
        drawCircle(tint, radius = r, center = topNode)
        drawCircle(tint, radius = r, center = bottomNode)
    }
}

@Composable
fun CloseVectorIcon(
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * 0.11f
        val pad = size.minDimension * 0.22f
        drawLine(
            color = tint,
            start = Offset(pad, pad),
            end = Offset(size.width - pad, size.height - pad),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tint,
            start = Offset(size.width - pad, pad),
            end = Offset(pad, size.height - pad),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
fun InfoVectorIcon(
    tint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * 0.09f
        val r = (size.minDimension - stroke * 2f) / 2f
        drawCircle(
            color = tint,
            radius = r,
            center = center,
            style = Stroke(width = stroke)
        )
        drawCircle(
            color = tint,
            radius = stroke * 0.72f,
            center = Offset(center.x, center.y - r * 0.36f)
        )
        drawLine(
            color = tint,
            start = Offset(center.x, center.y - r * 0.06f),
            end = Offset(center.x, center.y + r * 0.46f),
            strokeWidth = stroke * 1.15f,
            cap = StrokeCap.Round
        )
    }
}

@Composable
fun DualLensVectorIcon(
    primaryTint: Color,
    accentTint: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val mainCenter = Offset(size.width * 0.42f, size.height * 0.44f)
        val mainR = size.minDimension * 0.31f
        drawCircle(color = primaryTint.copy(alpha = 0.16f), radius = mainR, center = mainCenter)
        drawCircle(
            color = primaryTint,
            radius = mainR,
            center = mainCenter,
            style = Stroke(width = size.minDimension * 0.07f)
        )
        drawCircle(color = primaryTint, radius = mainR * 0.44f, center = mainCenter)

        val pipCenter = Offset(size.width * 0.71f, size.height * 0.68f)
        val pipR = size.minDimension * 0.20f
        drawCircle(color = accentTint.copy(alpha = 0.24f), radius = pipR, center = pipCenter)
        drawCircle(
            color = accentTint,
            radius = pipR,
            center = pipCenter,
            style = Stroke(width = size.minDimension * 0.065f)
        )
        drawCircle(color = accentTint, radius = pipR * 0.42f, center = pipCenter)
    }
}

@Composable
fun SimulatedCameraBackdrop(
    isFront: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        if (!isFront) {
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF1D3557),
                        Color(0xFF457B9D),
                        Color(0xFFA8DADC)
                    )
                )
            )
            drawCircle(
                color = Color(0xFFFFD166).copy(alpha = 0.85f),
                radius = size.minDimension * 0.11f,
                center = Offset(size.width * 0.74f, size.height * 0.26f)
            )
            val mountainBack = Path().apply {
                moveTo(0f, size.height * 0.72f)
                lineTo(size.width * 0.34f, size.height * 0.46f)
                lineTo(size.width * 0.68f, size.height * 0.66f)
                lineTo(size.width, size.height * 0.50f)
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
                close()
            }
            drawPath(mountainBack, color = Color(0xFF1E293B))
            val mountainFront = Path().apply {
                moveTo(0f, size.height * 0.80f)
                lineTo(size.width * 0.52f, size.height * 0.56f)
                lineTo(size.width, size.height * 0.78f)
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
                close()
            }
            drawPath(mountainFront, color = Color(0xFF0F172A))

            val thirdW = size.width / 3f
            val thirdH = size.height / 3f
            val gridColor = Color.White.copy(alpha = 0.14f)
            drawLine(gridColor, Offset(thirdW, 0f), Offset(thirdW, size.height), strokeWidth = 1.5f)
            drawLine(gridColor, Offset(thirdW * 2f, 0f), Offset(thirdW * 2f, size.height), strokeWidth = 1.5f)
            drawLine(gridColor, Offset(0f, thirdH), Offset(size.width, thirdH), strokeWidth = 1.5f)
            drawLine(gridColor, Offset(0f, thirdH * 2f), Offset(size.width, thirdH * 2f), strokeWidth = 1.5f)
        } else {
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF3B82F6),
                        Color(0xFF6D28D9),
                        Color(0xFF1E1B4B)
                    )
                )
            )
            val headR = size.minDimension * 0.19f
            val headCenter = Offset(size.width * 0.5f, size.height * 0.40f)
            drawCircle(
                color = Color.White.copy(alpha = 0.88f),
                radius = headR,
                center = headCenter
            )
            drawArc(
                color = Color.White.copy(alpha = 0.82f),
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = true,
                topLeft = Offset(size.width * 0.18f, size.height * 0.62f),
                size = Size(size.width * 0.64f, size.height * 0.52f)
            )
        }
    }
}
