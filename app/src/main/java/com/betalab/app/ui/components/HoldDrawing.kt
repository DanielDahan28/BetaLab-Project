package com.betalab.app.ui.components

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.betalab.app.model.Hold
import com.betalab.app.model.HoldRole
import com.betalab.app.model.HoldShape
import com.betalab.app.model.NormPoint
import kotlin.math.hypot

fun parseHoldColor(hex: String): Color {
    return runCatching {
        Color(android.graphics.Color.parseColor(hex))
    }.getOrDefault(Color(0xFFE74C3C))
}

/**
 * Retro Flash role-coded border colors: separates hold function from plastic color.
 */
fun roleBorderColor(role: HoldRole, isWallFeature: Boolean): Color {
    if (isWallFeature) return Color(0xFFF97316) // Vibrant Orange for Wall Features / Volumes
    return when (role) {
        HoldRole.START -> Color(0xFF22C55E)     // Vibrant Green
        HoldRole.HAND -> Color(0xFF38BDF8)      // Vibrant Sky/Cyan
        HoldRole.FOOT -> Color(0xFFFACC15)      // Vibrant Yellow/Gold
        HoldRole.FINISH -> Color(0xFFF43F5E)    // Vibrant Rose/Magenta
    }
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
 * Builds a smooth closed organic Path from normalized contour points using midpoint quadratic curves.
 */
fun buildSmoothContourPath(
    contour: List<NormPoint>,
    width: Float,
    height: Float
): Path {
    val path = Path()
    if (contour.size < 3) return path
    val n = contour.size
    val pts = Array(n) { i -> Offset(contour[i].x * width, contour[i].y * height) }

    val startMid = Offset(
        (pts[n - 1].x + pts[0].x) * 0.5f,
        (pts[n - 1].y + pts[0].y) * 0.5f
    )
    path.moveTo(startMid.x, startMid.y)
    for (i in 0 until n) {
        val curr = pts[i]
        val next = pts[(i + 1) % n]
        val mid = Offset((curr.x + next.x) * 0.5f, (curr.y + next.y) * 0.5f)
        path.quadraticTo(curr.x, curr.y, mid.x, mid.y)
    }
    path.close()
    return path
}

/**
 * Builds a sharp straight-edge closed polygon Path for geometric wall volumes/features.
 */
fun buildSharpPolygonPath(
    contour: List<NormPoint>,
    width: Float,
    height: Float
): Path {
    val path = Path()
    if (contour.size < 3) return path
    path.moveTo(contour[0].x * width, contour[0].y * height)
    for (i in 1 until contour.size) {
        path.lineTo(contour[i].x * width, contour[i].y * height)
    }
    path.close()
    return path
}

/**
 * Builds the spotlight clip & stroke path for any photo hold:
 * - Retro Flash circular Ring hold
 * - Sharp geometric polygon (volume / feature)
 * - Smooth organic contour (auto-detected or magic-wand hold)
 */
fun buildSpotlightHoldPath(hold: Hold, width: Float, height: Float): Path? {
    if (hold.isRing) {
        val cx = hold.x * width
        val cy = hold.y * height
        val r = (hold.ringRadius.coerceIn(0.014f, 0.22f) * minOf(width, height)).coerceAtLeast(8f)
        return Path().apply {
            addOval(Rect(cx - r, cy - r, cx + r, cy + r))
        }
    }
    if (hold.contour.size >= 3) {
        return if (hold.isSharpPolygon) {
            buildSharpPolygonPath(hold.contour, width, height)
        } else {
            buildSmoothContourPath(hold.contour, width, height)
        }
    }
    return null
}

fun isSpotlightHold(hold: Hold): Boolean = hold.isRing || hold.contour.size >= 3

/**
 * Ray-casting point-in-polygon hit test in normalized 0..1 coordinates.
 */
fun isPointInContour(nx: Float, ny: Float, contour: List<NormPoint>): Boolean {
    if (contour.size < 3) return false
    var inside = false
    var j = contour.lastIndex
    for (i in contour.indices) {
        val xi = contour[i].x
        val yi = contour[i].y
        val xj = contour[j].x
        val yj = contour[j].y
        val intersect = ((yi > ny) != (yj > ny)) &&
            (nx < (xj - xi) * (ny - yi) / ((yj - yi).takeIf { it != 0f } ?: 1e-6f) + xi)
        if (intersect) inside = !inside
        j = i
    }
    return inside
}

/**
 * Unified hit test for circular Ring holds and polygonal Contour holds.
 */
fun isPointInSpotlightHold(
    nx: Float,
    ny: Float,
    hold: Hold,
    canvasWidth: Float,
    canvasHeight: Float
): Boolean {
    if (hold.isRing) {
        val rPx = hold.ringRadius.coerceIn(0.014f, 0.22f) * minOf(canvasWidth, canvasHeight)
        val distPx = hypot((hold.x - nx) * canvasWidth, (hold.y - ny) * canvasHeight)
        return distPx <= rPx * 1.15f
    }
    if (hold.contour.size >= 3) {
        return isPointInContour(nx, ny, hold.contour)
    }
    return false
}

private fun holdBoundsPx(hold: Hold, width: Float, height: Float): Rect {
    if (hold.isRing) {
        val cx = hold.x * width
        val cy = hold.y * height
        val r = hold.ringRadius.coerceIn(0.014f, 0.22f) * minOf(width, height)
        return Rect(cx - r, cy - r, cx + r, cy + r)
    }
    var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
    var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
    for (pt in hold.contour) {
        val px = pt.x * width; val py = pt.y * height
        if (px < minX) minX = px
        if (px > maxX) maxX = px
        if (py < minY) minY = py
        if (py > maxY) maxY = py
    }
    if (minX > maxX) {
        val cx = hold.x * width; val cy = hold.y * height
        return Rect(cx - 20f, cy - 20f, cx + 20f, cy + 20f)
    }
    return Rect(minX, minY, maxX, maxY)
}

private fun grayscaleDimFilter(dimFactor: Float = 0.40f): ColorFilter {
    val r = 0.2126f * dimFactor
    val g = 0.7152f * dimFactor
    val b = 0.0722f * dimFactor
    return ColorFilter.colorMatrix(
        ColorMatrix(
            floatArrayOf(
                r, g, b, 0f, 0f,
                r, g, b, 0f, 0f,
                r, g, b, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )
}

private fun vibrantPopFilter(): ColorFilter {
    val sat = 1.24f
    val bright = 1.07f
    val inv = 1f - sat
    val lr = 0.2126f * inv
    val lg = 0.7152f * inv
    val lb = 0.0722f * inv
    return ColorFilter.colorMatrix(
        ColorMatrix(
            floatArrayOf(
                (lr + sat) * bright, lg * bright, lb * bright, 0f, 4f,
                lr * bright, (lg + sat) * bright, lb * bright, 0f, 4f,
                lr * bright, lg * bright, (lb + sat) * bright, 0f, 4f,
                0f, 0f, 0f, 1f, 0f
            )
        )
    )
}

/**
 * Renders the climbing wall in Retro Flash Spotlight style:
 * - Background photo is darkened grayscale
 * - Spotlight holds (real contours, manual polygons, AND circular rings) reveal full vibrant photo pixels
 * - Crisp role-coded borders (Green Start, Cyan Hand, Yellow Foot, Rose Finish, Orange Volume)
 */
fun DrawScope.drawWallWithHighlightedHolds(
    wallBitmap: ImageBitmap?,
    holds: List<Hold>,
    selectedHoldId: String?,
    spotlightMode: Boolean,
    showStepBadges: Boolean = false,
    bgDimFactor: Float = 0.40f,
    roleColorBorders: Boolean = true,
    markedForDeleteIds: Set<String> = emptySet(),
    draftPolygonVertices: List<NormPoint> = emptyList()
) {
    val dstW = size.width.toInt().coerceAtLeast(1)
    val dstH = size.height.toInt().coerceAtLeast(1)
    val dstSize = IntSize(dstW, dstH)

    val spotlightHolds = holds.filter { isSpotlightHold(it) }
    val templateHolds = holds.filterNot { isSpotlightHold(it) }

    // 1. Wall background (sleek dark grayscale when spotlight is active)
    if (wallBitmap != null) {
        val useGrayscaleBg = spotlightMode && (spotlightHolds.isNotEmpty() || draftPolygonVertices.isNotEmpty())
        drawImage(
            image = wallBitmap,
            dstOffset = IntOffset.Zero,
            dstSize = dstSize,
            colorFilter = if (useGrayscaleBg) grayscaleDimFilter(bgDimFactor) else null
        )
    } else {
        drawDefaultClimbingWall()
    }

    // 2. Render Spotlight Holds (Volumes first, then smaller holds on top)
    if (spotlightHolds.isNotEmpty()) {
        val unit = minOf(size.width, size.height) * 0.008f
        val ordered = spotlightHolds.sortedByDescending { it.isWallFeature }
        val holdPaths = ordered.mapNotNull { hold ->
            val p = buildSpotlightHoldPath(hold, size.width, size.height) ?: return@mapNotNull null
            hold to p
        }

        val drawPopoutPixels = wallBitmap != null && spotlightMode

        // 2a. Lift shadow & soft ambient halo
        for ((hold, path) in holdPaths) {
            val isSel = hold.id == selectedHoldId
            val rimBase = if (roleColorBorders) {
                roleBorderColor(hold.role, hold.isWallFeature)
            } else {
                parseHoldColor(hold.colorHex)
            }

            if (drawPopoutPixels) {
                withTransform({ translate(unit * 0.9f, unit * 1.25f) }) {
                    drawPath(path = path, color = Color(0x99000000))
                }
            }

            drawPath(
                path = path,
                color = if (isSel) Color(0xCCFFFFFF) else rimBase.copy(alpha = if (drawPopoutPixels) 0.36f else 0.50f),
                style = Stroke(
                    width = if (isSel) unit * 2.5f else unit * 1.55f,
                    join = if (hold.isSharpPolygon) StrokeJoin.Miter else StrokeJoin.Round,
                    cap = StrokeCap.Round
                )
            )
        }

        // 2b. Clip to union of all spotlight holds/rings/volumes and paint ORIGINAL vibrant photo!
        if (drawPopoutPixels) {
            val unionPath = Path().apply {
                for ((_, path) in holdPaths) addPath(path)
            }
            clipPath(unionPath) {
                drawImage(
                    image = wallBitmap!!,
                    dstOffset = IntOffset.Zero,
                    dstSize = dstSize,
                    colorFilter = vibrantPopFilter()
                )
            }
        }

        // 2c. Sharp Retro Flash role border, delete overlay & optional step badge
        val deleteDash = PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f)
        for ((hold, path) in holdPaths) {
            val isSel = hold.id == selectedHoldId
            val isMarkedDel = hold.id in markedForDeleteIds
            val rimColor = if (roleColorBorders) {
                roleBorderColor(hold.role, hold.isWallFeature)
            } else {
                parseHoldColor(hold.colorHex).lighten(0.35f)
            }
            val joinStyle = if (hold.isSharpPolygon) StrokeJoin.Miter else StrokeJoin.Round

            if (isMarkedDel) {
                drawPath(path = path, color = Color(0x66EF4444))
                drawPath(
                    path = path,
                    color = Color(0xFFFF3B30),
                    style = Stroke(
                        width = (unit * 1.2f).coerceAtLeast(3.5f),
                        pathEffect = deleteDash,
                        join = joinStyle,
                        cap = StrokeCap.Round
                    )
                )
            } else {
                val baseStroke = if (hold.isRing) (unit * 0.85f).coerceAtLeast(3.2f) else (unit * 0.72f).coerceAtLeast(2.6f)
                drawPath(
                    path = path,
                    color = if (isSel) Color.White else rimColor,
                    style = Stroke(
                        width = if (isSel) (baseStroke * 1.35f) else baseStroke,
                        join = joinStyle,
                        cap = StrokeCap.Round
                    )
                )
            }

            val bounds = holdBoundsPx(hold, size.width, size.height)

            // Double-ring indicator for Start/Finish when using role-based Retro Flash styling
            if (!isMarkedDel && !hold.isWallFeature && (hold.role == HoldRole.START || hold.role == HoldRole.FINISH)) {
                val tapeColor = roleBorderColor(hold.role, false)
                val cx = (bounds.left + bounds.right) * 0.5f
                val halfSpan = ((bounds.width) * 0.32f).coerceIn(12f, 36f)
                drawLine(
                    color = tapeColor,
                    start = Offset(cx - halfSpan, bounds.bottom + unit * 1.0f),
                    end = Offset(cx + halfSpan, bounds.bottom + unit * 1.0f),
                    strokeWidth = (unit * 0.9f).coerceAtLeast(3.5f),
                    cap = StrokeCap.Round
                )
            }

            if (showStepBadges) {
                val badgeRadius = (minOf(size.width, size.height) * 0.022f).coerceIn(14f, 28f)
                val badgeCenter = Offset(
                    (bounds.right + badgeRadius * 0.25f).coerceAtMost(size.width - badgeRadius),
                    (bounds.top - badgeRadius * 0.20f).coerceAtLeast(badgeRadius)
                )
                drawStepBadge(badgeCenter, badgeRadius, hold.stepOrder, hold.note.isNotBlank(), isMarkedDelete = isMarkedDel)
            }
        }
    }

    // 3. Render non-segmented template/demo holds
    for (hold in templateHolds) {
        val isMarkedDel = hold.id in markedForDeleteIds
        drawSculptedHold(
            hold = hold,
            isSelected = hold.id == selectedHoldId,
            showStepBadge = showStepBadges,
            isMarkedDelete = isMarkedDel
        )
    }

    // 4. Live Manual Polygon Drafting Overlay (for drawing sharp wall volumes in 3-5 taps!)
    if (draftPolygonVertices.isNotEmpty()) {
        val unit = minOf(size.width, size.height) * 0.008f
        val pts = draftPolygonVertices.map { Offset(it.x * size.width, it.y * size.height) }

        if (pts.size >= 3) {
            val fillPath = Path().apply {
                moveTo(pts[0].x, pts[0].y)
                for (i in 1 until pts.size) lineTo(pts[i].x, pts[i].y)
                close()
            }
            drawPath(fillPath, color = Color(0x38F97316))
        }

        val draftDash = PathEffect.dashPathEffect(floatArrayOf(12f, 7f), 0f)
        for (i in 0 until pts.lastIndex) {
            drawLine(
                color = Color(0xFFF97316),
                start = pts[i],
                end = pts[i + 1],
                strokeWidth = (unit * 0.85f).coerceAtLeast(3f),
                cap = StrokeCap.Round
            )
        }
        if (pts.size >= 3) {
            drawLine(
                color = Color(0xCCFBBF24),
                start = pts.last(),
                end = pts.first(),
                strokeWidth = (unit * 0.7f).coerceAtLeast(2.5f),
                pathEffect = draftDash,
                cap = StrokeCap.Round
            )
        }

        pts.forEachIndexed { idx, pt ->
            val isFirst = idx == 0
            val r = (unit * if (isFirst && pts.size >= 3) 1.85f else 1.3f).coerceIn(7f, 16f)
            if (isFirst && pts.size >= 3) {
                drawCircle(Color(0x5522C55E), radius = r * 1.7f, center = pt)
            }
            drawCircle(if (isFirst && pts.size >= 3) Color(0xFF22C55E) else Color(0xFFF97316), radius = r, center = pt)
            drawCircle(Color.White, radius = r, center = pt, style = Stroke(width = 2.5f))
        }
    }
}

private fun DrawScope.drawStepBadge(
    center: Offset,
    radius: Float,
    stepOrder: Int,
    hasNote: Boolean,
    isMarkedDelete: Boolean = false
) {
    drawCircle(
        color = if (isMarkedDelete) Color(0xFFDC2626) else Color(0xE80F1419),
        radius = radius,
        center = center
    )
    drawCircle(
        color = when {
            isMarkedDelete -> Color.White
            hasNote -> Color(0xFFFF7A3D)
            else -> Color(0xFF94A3B8)
        },
        radius = radius,
        center = center,
        style = Stroke(width = (radius * 0.15f).coerceAtLeast(2f))
    )
    val textPaint = Paint().apply {
        color = android.graphics.Color.WHITE
        textSize = radius * 1.22f
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        isAntiAlias = true
    }
    val textBaselineOffset = (textPaint.descent() + textPaint.ascent()) / 2f
    drawContext.canvas.nativeCanvas.drawText(
        stepOrder.toString(),
        center.x,
        center.y - textBaselineOffset,
        textPaint
    )
}

fun DrawScope.drawDefaultClimbingWall() {
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF28323D), Color(0xFF1E2630), Color(0xFF181F28))
        )
    )
    val seamColor = Color(0x33000000)
    for (r in 1 until 4) {
        val y = size.height * r / 4
        drawLine(seamColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 2.5f)
    }
    for (c in 1 until 3) {
        val x = size.width * c / 3
        drawLine(seamColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.5f)
    }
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

fun DrawScope.drawSculptedHold(
    hold: Hold,
    isSelected: Boolean,
    showStepBadge: Boolean = true,
    isMarkedDelete: Boolean = false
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
        if (isMarkedDelete) {
            drawPath(path = path, color = Color(0xBBFF3B30), style = Stroke(width = (baseRadius * 0.28f).coerceAtLeast(5f)))
        } else if (isSelected) {
            drawPath(path = path, color = Color(0x8838BDF8), style = Stroke(width = (baseRadius * 0.24f).coerceAtLeast(4f)))
        }
        withTransform({ translate(baseRadius * 0.22f, baseRadius * 0.30f) }) {
            drawPath(path = path, color = Color(0x70000000))
        }
        withTransform({ translate(baseRadius * 0.08f, baseRadius * 0.12f) }) {
            drawPath(path = path, color = baseColor.darken(0.42f))
        }
        drawPath(
            path = path,
            brush = Brush.linearGradient(
                colors = listOf(baseColor.lighten(0.32f), baseColor, baseColor.darken(0.28f)),
                start = Offset(-baseRadius, -baseRadius),
                end = Offset(baseRadius, baseRadius)
            )
        )
        when (hold.shape) {
            HoldShape.JUG -> drawLine(
                color = baseColor.darken(0.45f),
                start = Offset(-baseRadius * 0.65f, -baseRadius * 0.35f),
                end = Offset(baseRadius * 0.65f, -baseRadius * 0.30f),
                strokeWidth = baseRadius * 0.24f,
                cap = StrokeCap.Round
            )
            HoldShape.POCKET -> drawCircle(
                color = baseColor.darken(0.58f),
                radius = baseRadius * 0.42f,
                center = Offset(0f, -baseRadius * 0.05f)
            )
            HoldShape.CRIMP -> drawLine(
                color = baseColor.lighten(0.48f),
                start = Offset(-baseRadius * 0.9f, -baseRadius * 0.18f),
                end = Offset(baseRadius * 0.9f, -baseRadius * 0.18f),
                strokeWidth = baseRadius * 0.14f,
                cap = StrokeCap.Round
            )
            HoldShape.VOLUME -> {
                val facet = Path().apply {
                    moveTo(0f, -baseRadius * 1.45f)
                    lineTo(baseRadius * 1.45f, baseRadius * 0.95f)
                    lineTo(0f, baseRadius * 0.2f)
                    close()
                }
                drawPath(facet, color = baseColor.darken(0.22f))
            }
            else -> drawCircle(
                color = Color(0x38FFFFFF),
                radius = baseRadius * 0.36f,
                center = Offset(-baseRadius * 0.25f, -baseRadius * 0.25f)
            )
        }
        drawPath(
            path = path,
            color = if (isSelected) Color.White else baseColor.darken(0.48f),
            style = Stroke(width = if (isSelected) (baseRadius * 0.09f).coerceAtLeast(2.5f) else (baseRadius * 0.055f).coerceAtLeast(1.5f))
        )
        if (hold.shape != HoldShape.VOLUME) {
            drawCircle(color = Color(0xAA0A0D12), radius = (baseRadius * 0.16f).coerceAtLeast(3f), center = Offset(0f, baseRadius * 0.15f))
            drawCircle(color = Color(0x66FFFFFF), radius = (baseRadius * 0.16f).coerceAtLeast(3f), center = Offset(0f, baseRadius * 0.15f), style = Stroke(width = 1.2f))
        }
    }

    if (hold.role == HoldRole.START || hold.role == HoldRole.FINISH) {
        val tapeColor = roleBorderColor(hold.role, false)
        drawLine(
            color = tapeColor,
            start = Offset(cx - baseRadius * 0.6f, cy + baseRadius * 1.15f),
            end = Offset(cx + baseRadius * 0.6f, cy + baseRadius * 1.15f),
            strokeWidth = (baseRadius * 0.16f).coerceAtLeast(3.5f),
            cap = StrokeCap.Round
        )
    }

    if (showStepBadge) {
        val badgeRadius = (baseRadius * 0.48f).coerceIn(14f, 32f)
        val badgeCenter = Offset(cx + baseRadius * 0.85f, cy - baseRadius * 0.85f)
        drawStepBadge(badgeCenter, badgeRadius, hold.stepOrder, hold.note.isNotBlank(), isMarkedDelete = isMarkedDelete)
    }
}

/**
 * Interactive picker renderer for Flash / Spray Wall selection & Wall Features selection.
 * Supports real contours, sharp polygons, AND circular Retro Flash rings!
 */
fun DrawScope.drawSelectableWallOverlay(
    wallBitmap: ImageBitmap?,
    existingHolds: List<Hold>,
    candidateHolds: List<Hold>,
    selectedOrder: List<String>,
    bgDimFactor: Float = 0.40f
) {
    val selectedIds = selectedOrder.toSet()
    val orderIndexMap = selectedOrder.withIndex().associate { (idx, id) -> id to (idx + 1) }
    val dstW = size.width.toInt().coerceAtLeast(1)
    val dstH = size.height.toInt().coerceAtLeast(1)
    val dstSize = IntSize(dstW, dstH)
    val unit = minOf(size.width, size.height) * 0.008f

    if (wallBitmap != null) {
        drawImage(
            image = wallBitmap,
            dstOffset = IntOffset.Zero,
            dstSize = dstSize,
            colorFilter = grayscaleDimFilter(bgDimFactor)
        )
    } else {
        drawDefaultClimbingWall()
    }

    val selectedCandidates = candidateHolds.filter { it.id in selectedIds }
    val unselectedCandidates = candidateHolds.filter { it.id !in selectedIds }

    val poppedHolds = (existingHolds + selectedCandidates).filter { isSpotlightHold(it) }
    val poppedPaths = poppedHolds.mapNotNull { h ->
        val p = buildSpotlightHoldPath(h, size.width, size.height) ?: return@mapNotNull null
        h to p
    }

    // 1. Unselected candidates drawn with crisp dashed outline
    val dashed = PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
    for (hold in unselectedCandidates) {
        val path = buildSpotlightHoldPath(hold, size.width, size.height) ?: continue
        val c = if (hold.isWallFeature) Color(0xFFF97316) else parseHoldColor(hold.colorHex)
        drawPath(path = path, color = c.copy(alpha = 0.14f))
        drawPath(
            path = path,
            color = c.copy(alpha = 0.78f),
            style = Stroke(
                width = (unit * 0.58f).coerceAtLeast(2f),
                pathEffect = dashed,
                join = if (hold.isSharpPolygon) StrokeJoin.Miter else StrokeJoin.Round,
                cap = StrokeCap.Round
            )
        )
    }

    // 2. Pop out selected & existing holds in vibrant full color
    if (poppedPaths.isNotEmpty()) {
        for ((hold, path) in poppedPaths) {
            withTransform({ translate(unit * 0.9f, unit * 1.25f) }) {
                drawPath(path = path, color = Color(0x99000000))
            }
            val glowColor = if (hold.isWallFeature) Color(0xFFF97316) else roleBorderColor(hold.role, false)
            drawPath(
                path = path,
                color = glowColor.copy(alpha = 0.45f),
                style = Stroke(
                    width = unit * 1.7f,
                    join = if (hold.isSharpPolygon) StrokeJoin.Miter else StrokeJoin.Round,
                    cap = StrokeCap.Round
                )
            )
        }

        if (wallBitmap != null) {
            val unionPath = Path().apply {
                for ((_, p) in poppedPaths) addPath(p)
            }
            clipPath(unionPath) {
                drawImage(
                    image = wallBitmap,
                    dstOffset = IntOffset.Zero,
                    dstSize = dstSize,
                    colorFilter = vibrantPopFilter()
                )
            }
        }

        for ((hold, path) in poppedPaths) {
            val stepNum = orderIndexMap[hold.id]
            val isFromSelection = stepNum != null
            val rimColor = when {
                hold.isWallFeature -> Color(0xFFF97316)
                isFromSelection -> Color.White
                else -> roleBorderColor(hold.role, false)
            }
            drawPath(
                path = path,
                color = rimColor,
                style = Stroke(
                    width = (unit * if (isFromSelection) 0.85f else 0.6f).coerceAtLeast(2.4f),
                    join = if (hold.isSharpPolygon) StrokeJoin.Miter else StrokeJoin.Round,
                    cap = StrokeCap.Round
                )
            )
            if (stepNum != null) {
                val bounds = holdBoundsPx(hold, size.width, size.height)
                val r = (minOf(size.width, size.height) * 0.022f).coerceIn(13f, 26f)
                val center = Offset(
                    (bounds.right + r * 0.25f).coerceAtMost(size.width - r),
                    (bounds.top - r * 0.2f).coerceAtLeast(r)
                )
                drawStepBadge(center, r, stepNum, hasNote = hold.isWallFeature)
            }
        }
    }
}
