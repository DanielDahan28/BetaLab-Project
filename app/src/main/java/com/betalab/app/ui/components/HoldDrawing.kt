package com.betalab.app.ui.components

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import com.betalab.app.model.Hold
import com.betalab.app.model.HoldRole
import com.betalab.app.model.HoldShape

fun parseHoldColor(hex: String): Color {
    return runCatching {
        Color(android.graphics.Color.parseColor(hex))
    }.getOrDefault(Color(0xFFE74C3C))
}

fun Color.lighten(factor: Float): Color = Color(
    red = (red + (1f - red) * factor).coerceIn(0f, 1f),
    green = (green + (1f - green) * factor).coerceIn(0f, 1f),
    blue = (blue + (1f - blue) * factor).coerceIn(0f, 1f),
    alpha = alpha
)

fun Color.darken(factor: Float): Color = Color(
    red = (red * (1f - factor)).coerceIn(0f, 1f),
    green = (green * (1f - factor)).coerceIn(0f, 1f),
    blue = (blue * (1f - factor)).coerceIn(0f, 1f),
    alpha = alpha
)

/**
 * Draws a textured plywood climbing wall background when no photo is attached.
 */
fun DrawScope.drawDefaultClimbingWall() {
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(
                Color(0xFF28323D),
                Color(0xFF1E2630),
                Color(0xFF181F28)
            )
        )
    )
    // Plywood panel seams
    val seamColor = Color(0x33000000)
    val rows = 4
    val cols = 3
    for (r in 1 until rows) {
        val y = size.height * r / rows
        drawLine(seamColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 2.5f)
    }
    for (c in 1 until cols) {
        val x = size.width * c / cols
        drawLine(seamColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.5f)
    }
    // T-nut grid holes
    val tNutColor = Color(0x280A0D12)
    val spacing = size.width / 10f
    var y = spacing * 0.6f
    while (y < size.height) {
        var x = spacing * 0.5f
        while (x < size.width) {
            drawCircle(tNutColor, radius = 2.5f, center = Offset(x, y))
            x += spacing
        }
        y += spacing
    }
}

private fun createHoldPath(shape: HoldShape, r: Float): Path {
    return Path().apply {
        when (shape) {
            HoldShape.JUG -> {
                moveTo(-r * 1.15f, r * 0.25f)
                cubicTo(-r * 1.25f, -r * 0.65f, -r * 0.35f, -r * 0.95f, r * 0.35f, -r * 0.85f)
                cubicTo(r * 1.15f, -r * 0.72f, r * 1.3f, r * 0.05f, r * 0.95f, r * 0.65f)
                cubicTo(r * 0.45f, r * 0.95f, -r * 0.75f, r * 0.95f, -r * 1.15f, r * 0.25f)
                close()
            }
            HoldShape.CRIMP -> {
                moveTo(-r * 1.25f, -r * 0.12f)
                cubicTo(-r * 0.8f, -r * 0.42f, r * 0.8f, -r * 0.42f, r * 1.25f, -r * 0.12f)
                cubicTo(r * 1.32f, r * 0.22f, r * 0.95f, r * 0.48f, r * 0.0f, r * 0.46f)
                cubicTo(-r * 0.95f, r * 0.48f, -r * 1.32f, r * 0.22f, -r * 1.25f, -r * 0.12f)
                close()
            }
            HoldShape.SLOPER -> {
                moveTo(-r * 1.25f, r * 0.15f)
                cubicTo(-r * 1.2f, -r * 0.95f, r * 1.2f, -r * 0.95f, r * 1.25f, r * 0.15f)
                cubicTo(r * 1.15f, r * 0.88f, -r * 1.15f, r * 0.88f, -r * 1.25f, r * 0.15f)
                close()
            }
            HoldShape.PINCH -> {
                moveTo(-r * 0.58f, -r * 1.15f)
                cubicTo(-r * 0.2f, -r * 1.32f, r * 0.35f, -r * 1.25f, r * 0.58f, -r * 0.9f)
                cubicTo(r * 0.72f, -r * 0.1f, r * 0.68f, r * 0.55f, r * 0.45f, r * 1.12f)
                cubicTo(r * 0.05f, r * 1.3f, -r * 0.45f, r * 1.2f, -r * 0.62f, r * 0.82f)
                cubicTo(-r * 0.72f, r * 0.1f, -r * 0.74f, -r * 0.55f, -r * 0.58f, -r * 1.15f)
                close()
            }
            HoldShape.POCKET -> {
                moveTo(-r * 1.05f, -r * 0.2f)
                cubicTo(-r * 0.95f, -r * 0.95f, r * 0.95f, -r * 0.95f, r * 1.05f, -r * 0.15f)
                cubicTo(r * 1.12f, r * 0.65f, r * 0.55f, r * 0.98f, 0f, r * 0.95f)
                cubicTo(-r * 0.65f, r * 0.98f, -r * 1.12f, r * 0.6f, -r * 1.05f, -r * 0.2f)
                close()
            }
            HoldShape.VOLUME -> {
                moveTo(0f, -r * 1.45f)
                lineTo(r * 1.45f, r * 0.95f)
                lineTo(-r * 1.45f, r * 0.95f)
                close()
            }
            HoldShape.FOOTHOLD -> {
                moveTo(-r * 0.85f, r * 0.05f)
                cubicTo(-r * 0.7f, -r * 0.52f, r * 0.7f, -r * 0.52f, r * 0.85f, r * 0.05f)
                cubicTo(r * 0.8f, r * 0.45f, -r * 0.8f, r * 0.45f, -r * 0.85f, r * 0.05f)
                close()
            }
        }
    }
}

/**
 * Draws a sculpted 3D-like climbing hold relief with directional shadow, bevel lighting,
 * pocket/lip recess, bolt hole, and step badge.
 */
fun DrawScope.drawSculptedHold(
    hold: Hold,
    isSelected: Boolean,
    showStepBadge: Boolean = true
) {
    val cx = hold.x * size.width
    val cy = hold.y * size.height
    val baseRadius = (minOf(size.width, size.height) * 0.048f) * hold.scale
    val baseColor = parseHoldColor(hold.colorHex)
    val path = createHoldPath(hold.shape, baseRadius)

    withTransform({
        translate(cx, cy)
        rotate(hold.rotationDeg, pivot = Offset.Zero)
    }) {
        // 1. Selection outer halo (scaled proportionally to hold size)
        if (isSelected) {
            drawPath(
                path = path,
                color = Color(0x8838BDF8),
                style = Stroke(width = (baseRadius * 0.24f).coerceAtLeast(4f))
            )
        }

        // 2. Cast shadow on wall (bottom-right offset)
        withTransform({
            translate(baseRadius * 0.22f, baseRadius * 0.30f)
        }) {
            drawPath(path = path, color = Color(0x70000000))
        }

        // 3. Dark underside bevel (3D thickness illusion)
        withTransform({
            translate(baseRadius * 0.08f, baseRadius * 0.12f)
        }) {
            drawPath(path = path, color = baseColor.darken(0.42f))
        }

        // 4. Sculpted main body with top-left light gradient
        drawPath(
            path = path,
            brush = Brush.linearGradient(
                colors = listOf(
                    baseColor.lighten(0.32f),
                    baseColor,
                    baseColor.darken(0.28f)
                ),
                start = Offset(-baseRadius, -baseRadius),
                end = Offset(baseRadius, baseRadius)
            )
        )

        // 5. Shape-specific sculptural detail (jug lip, pocket cavity, volume facet, crimp edge)
        when (hold.shape) {
            HoldShape.JUG -> {
                drawLine(
                    color = baseColor.darken(0.45f),
                    start = Offset(-baseRadius * 0.65f, -baseRadius * 0.35f),
                    end = Offset(baseRadius * 0.65f, -baseRadius * 0.30f),
                    strokeWidth = baseRadius * 0.24f,
                    cap = StrokeCap.Round
                )
            }
            HoldShape.POCKET -> {
                drawCircle(
                    color = baseColor.darken(0.58f),
                    radius = baseRadius * 0.42f,
                    center = Offset(0f, -baseRadius * 0.05f)
                )
            }
            HoldShape.CRIMP -> {
                drawLine(
                    color = baseColor.lighten(0.48f),
                    start = Offset(-baseRadius * 0.9f, -baseRadius * 0.18f),
                    end = Offset(baseRadius * 0.9f, -baseRadius * 0.18f),
                    strokeWidth = baseRadius * 0.14f,
                    cap = StrokeCap.Round
                )
            }
            HoldShape.VOLUME -> {
                val facet = Path().apply {
                    moveTo(0f, -baseRadius * 1.45f)
                    lineTo(baseRadius * 1.45f, baseRadius * 0.95f)
                    lineTo(0f, baseRadius * 0.2f)
                    close()
                }
                drawPath(facet, color = baseColor.darken(0.22f))
            }
            else -> {
                // Soft top specular highlight
                drawCircle(
                    color = Color(0x38FFFFFF),
                    radius = baseRadius * 0.36f,
                    center = Offset(-baseRadius * 0.25f, -baseRadius * 0.25f)
                )
            }
        }

        // 6. Crisp rim contour
        drawPath(
            path = path,
            color = if (isSelected) Color.White else baseColor.darken(0.48f),
            style = Stroke(width = if (isSelected) (baseRadius * 0.09f).coerceAtLeast(2.5f) else (baseRadius * 0.055f).coerceAtLeast(1.5f))
        )

        // 7. Recessed bolt hole
        if (hold.shape != HoldShape.VOLUME) {
            drawCircle(
                color = Color(0xAA0A0D12),
                radius = (baseRadius * 0.16f).coerceAtLeast(3f),
                center = Offset(0f, baseRadius * 0.15f)
            )
            drawCircle(
                color = Color(0x66FFFFFF),
                radius = (baseRadius * 0.16f).coerceAtLeast(3f),
                center = Offset(0f, baseRadius * 0.15f),
                style = Stroke(width = 1.2f)
            )
        }
    }

    // 8. Start/Finish tape markers & Step badge (upright, scaled proportionally)
    if (hold.role == HoldRole.START || hold.role == HoldRole.FINISH) {
        val tapeColor = if (hold.role == HoldRole.START) Color(0xFF22C55E) else Color(0xFF38BDF8)
        drawLine(
            color = tapeColor,
            start = Offset(cx - baseRadius * 0.6f, cy + baseRadius * 1.15f),
            end = Offset(cx + baseRadius * 0.6f, cy + baseRadius * 1.15f),
            strokeWidth = (baseRadius * 0.16f).coerceAtLeast(3.5f),
            cap = StrokeCap.Round
        )
    }

    if (showStepBadge) {
        val badgeRadius = (baseRadius * 0.48f).coerceIn(14f, 34f)
        val badgeCenter = Offset(cx + baseRadius * 0.85f, cy - baseRadius * 0.85f)
        drawCircle(
            color = Color(0xE60F1419),
            radius = badgeRadius,
            center = badgeCenter
        )
        drawCircle(
            color = if (hold.note.isNotBlank()) Color(0xFFFF7A3D) else Color(0xFF94A3B8),
            radius = badgeRadius,
            center = badgeCenter,
            style = Stroke(width = (badgeRadius * 0.15f).coerceAtLeast(2f))
        )
        val textPaint = Paint().apply {
            color = android.graphics.Color.WHITE
            textSize = badgeRadius * 1.25f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            isAntiAlias = true
        }
        val textBaselineOffset = (textPaint.descent() + textPaint.ascent()) / 2f
        drawContext.canvas.nativeCanvas.drawText(
            hold.stepOrder.toString(),
            badgeCenter.x,
            badgeCenter.y - textBaselineOffset,
            textPaint
        )
    }
}
