package com.betalab.app.ui.components

import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.betalab.app.model.ImageEditParams
import com.betalab.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private enum class CropHandle {
    TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT,
    LEFT, RIGHT, TOP, BOTTOM,
    MOVE
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImageCropDialog(
    imageUri: Uri,
    initialEdit: ImageEditParams = ImageEditParams(),
    loadBitmap: (Uri) -> Bitmap?,
    confirmLabel: String = "אשר חיתוך",
    skipLabel: String? = "ללא חיתוך",
    showRescanToggle: Boolean = false,
    onConfirm: (ImageEditParams, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val density = LocalDensity.current
    val cornerHitPx = with(density) { 30.dp.toPx() }
    val edgeHitPx = with(density) { 24.dp.toPx() }

    val baseBitmap by produceState<Bitmap?>(initialValue = null, key1 = imageUri) {
        value = withContext(Dispatchers.IO) { loadBitmap(imageUri) }
    }

    var left by remember(imageUri, initialEdit) { mutableFloatStateOf(initialEdit.left.coerceIn(0f, 0.85f)) }
    var top by remember(imageUri, initialEdit) { mutableFloatStateOf(initialEdit.top.coerceIn(0f, 0.85f)) }
    var right by remember(imageUri, initialEdit) { mutableFloatStateOf(initialEdit.right.coerceIn(0.15f, 1f)) }
    var bottom by remember(imageUri, initialEdit) { mutableFloatStateOf(initialEdit.bottom.coerceIn(0.15f, 1f)) }
    var rotationDeg by remember(imageUri, initialEdit) { mutableIntStateOf(((initialEdit.rotationDeg % 360) + 360) % 360) }
    var brightness by remember(imageUri, initialEdit) { mutableFloatStateOf(initialEdit.brightness.coerceIn(-45f, 45f)) }
    var contrast by remember(imageUri, initialEdit) { mutableFloatStateOf(initialEdit.contrast.coerceIn(0.7f, 1.5f)) }
    var showLightingControls by remember { mutableStateOf(false) }
    var rescanAfterCrop by remember { mutableStateOf(true) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    // Create rotated preview ImageBitmap safely without recycling the source Bitmap
    val displayImage by remember(baseBitmap, rotationDeg) {
        derivedStateOf<ImageBitmap?> {
            val src = baseBitmap ?: return@derivedStateOf null
            if (rotationDeg == 0) {
                src.asImageBitmap()
            } else {
                val m = Matrix().apply { postRotate(rotationDeg.toFloat()) }
                runCatching {
                    Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true).asImageBitmap()
                }.getOrElse { src.asImageBitmap() }
            }
        }
    }

    val aspectRatio = remember(displayImage) {
        val img = displayImage
        if (img != null && img.height > 0) {
            (img.width.toFloat() / img.height.toFloat()).coerceIn(0.35f, 2.5f)
        } else 0.75f
    }

    val curLeft by rememberUpdatedState(left)
    val curTop by rememberUpdatedState(top)
    val curRight by rememberUpdatedState(right)
    val curBottom by rememberUpdatedState(bottom)

    val submitCrop: () -> Unit = {
        onConfirm(
            ImageEditParams(
                left = left,
                top = top,
                right = right,
                bottom = bottom,
                rotationDeg = rotationDeg,
                brightness = brightness,
                contrast = contrast
            ),
            rescanAfterCrop
        )
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = true
        )
    ) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding(),
            containerColor = BgDark,
            topBar = {
                Surface(color = SurfaceDark) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = "סגור", tint = TextSecondary)
                            }
                            Column {
                                Text(
                                    "עריכה וחיתוך שוליים",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = TextPrimary,
                                    maxLines = 1
                                )
                                Text(
                                    "גרור פינות או צלעות לאזור המסלול",
                                    fontSize = 11.sp,
                                    color = TextSecondary,
                                    maxLines = 1
                                )
                            }
                        }
                        // Pinned quick-confirm button at top too — impossible to get cut off!
                        Button(
                            onClick = submitCrop,
                            enabled = displayImage != null,
                            colors = ButtonDefaults.buttonColors(containerColor = AccentOrange),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Rounded.Check, contentDescription = null, tint = Color(0xFF1A0D06), modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("אשר", color = Color(0xFF1A0D06), fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                    }
                }
            },
            bottomBar = {
                Surface(
                    color = SurfaceDark,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val pctW = ((right - left) * 100).roundToInt()
                            val pctH = ((bottom - top) * 100).roundToInt()
                            Text(
                                "אזור נבחר: $pctW% רוחב × $pctH% גובה",
                                fontSize = 12.sp,
                                color = AccentCyan,
                                fontWeight = FontWeight.Medium
                            )
                            if (showRescanToggle) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Checkbox(
                                        checked = rescanAfterCrop,
                                        onCheckedChange = { rescanAfterCrop = it },
                                        modifier = Modifier.size(24.dp)
                                    )
                                    Text("זהה מסלולים מחדש", fontSize = 12.sp, color = TextPrimary)
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (skipLabel != null) {
                                OutlinedButton(
                                    onClick = { onConfirm(ImageEditParams(), rescanAfterCrop) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(skipLabel, fontSize = 13.sp, maxLines = 1)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = onDismiss,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("ביטול", fontSize = 13.sp, maxLines = 1)
                                }
                            }

                            Button(
                                onClick = submitCrop,
                                enabled = displayImage != null,
                                colors = ButtonDefaults.buttonColors(containerColor = AccentOrange),
                                modifier = Modifier.weight(1.35f)
                            ) {
                                Icon(Icons.Rounded.Check, contentDescription = null, tint = Color(0xFF1A0D06), modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(confirmLabel, color = Color(0xFF1A0D06), fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {

                // Quick edit tools toolbar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            rotationDeg = (rotationDeg + 90) % 360
                            left = 0f; top = 0f; right = 1f; bottom = 1f
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.RotateRight, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("סובב 90°", fontSize = 11.sp, maxLines = 1)
                    }

                    OutlinedButton(
                        onClick = {
                            // Trim 10% margins quickly from current rect
                            val w = right - left
                            val h = bottom - top
                            if (w > 0.30f && h > 0.30f) {
                                left = (left + w * 0.10f).coerceAtMost(right - 0.15f)
                                right = (right - w * 0.10f).coerceAtLeast(left + 0.15f)
                                top = (top + h * 0.08f).coerceAtMost(bottom - 0.15f)
                                bottom = (bottom - h * 0.10f).coerceAtLeast(top + 0.15f)
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.CropFree, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("חתוך שוליים", fontSize = 11.sp, maxLines = 1)
                    }

                    FilterChip(
                        selected = showLightingControls || abs(brightness) >= 1f || abs(contrast - 1f) >= 0.02f,
                        onClick = { showLightingControls = !showLightingControls },
                        leadingIcon = {
                            Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(15.dp))
                        },
                        label = { Text("תאורה", fontSize = 11.sp) }
                    )

                    TextButton(
                        onClick = {
                            left = 0f; top = 0f; right = 1f; bottom = 1f
                            rotationDeg = 0; brightness = 0f; contrast = 1f
                        },
                        contentPadding = PaddingValues(horizontal = 6.dp)
                    ) {
                        Text("איפוס", fontSize = 11.sp, color = TextSecondary)
                    }
                }

                // Collapsible Brightness & Contrast panel
                if (showLightingControls) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, BorderSubtle, RoundedCornerShape(12.dp))
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("בהירות:", fontSize = 11.sp, color = TextSecondary, modifier = Modifier.width(52.dp))
                                Slider(
                                    value = brightness,
                                    onValueChange = { brightness = it },
                                    valueRange = -45f..45f,
                                    modifier = Modifier.weight(1f),
                                    colors = SliderDefaults.colors(thumbColor = AccentOrange, activeTrackColor = AccentOrange)
                                )
                                Text("${brightness.roundToInt()}", fontSize = 11.sp, color = TextPrimary, modifier = Modifier.width(28.dp))
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("ניגודיות:", fontSize = 11.sp, color = TextSecondary, modifier = Modifier.width(52.dp))
                                Slider(
                                    value = contrast,
                                    onValueChange = { contrast = it },
                                    valueRange = 0.7f..1.5f,
                                    modifier = Modifier.weight(1f),
                                    colors = SliderDefaults.colors(thumbColor = AccentCyan, activeTrackColor = AccentCyan)
                                )
                                Text("${(contrast * 100).roundToInt()}%", fontSize = 11.sp, color = TextPrimary, modifier = Modifier.width(34.dp))
                            }
                        }
                    }
                }

                // Main Large Interactive Crop Canvas
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF090C10))
                        .border(1.dp, BorderSubtle, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    val img = displayImage
                    if (img == null) {
                        CircularProgressIndicator(color = AccentOrange)
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .aspectRatio(aspectRatio, matchHeightConstraintsFirst = false)
                                    .clip(RoundedCornerShape(8.dp))
                                    .onSizeChanged { canvasSize = it }
                                    .pointerInput(imageUri, rotationDeg) {
                                        awaitEachGesture {
                                            val down = awaitFirstDown(requireUnconsumed = false)
                                            if (canvasSize.width == 0 || canvasSize.height == 0) return@awaitEachGesture
                                            val w = canvasSize.width.toFloat()
                                            val h = canvasSize.height.toFloat()
                                            val lx = curLeft * w
                                            val ty = curTop * h
                                            val rx = curRight * w
                                            val by = curBottom * h
                                            val px = down.position.x
                                            val py = down.position.y

                                            val handle = when {
                                                hypot(px - lx, py - ty) <= cornerHitPx -> CropHandle.TOP_LEFT
                                                hypot(px - rx, py - ty) <= cornerHitPx -> CropHandle.TOP_RIGHT
                                                hypot(px - lx, py - by) <= cornerHitPx -> CropHandle.BOTTOM_LEFT
                                                hypot(px - rx, py - by) <= cornerHitPx -> CropHandle.BOTTOM_RIGHT
                                                abs(px - lx) <= edgeHitPx && py in (ty - edgeHitPx)..(by + edgeHitPx) -> CropHandle.LEFT
                                                abs(px - rx) <= edgeHitPx && py in (ty - edgeHitPx)..(by + edgeHitPx) -> CropHandle.RIGHT
                                                abs(py - ty) <= edgeHitPx && px in (lx - edgeHitPx)..(rx + edgeHitPx) -> CropHandle.TOP
                                                abs(py - by) <= edgeHitPx && px in (lx - edgeHitPx)..(rx + edgeHitPx) -> CropHandle.BOTTOM
                                                px in lx..rx && py in ty..by -> CropHandle.MOVE
                                                else -> null
                                            } ?: return@awaitEachGesture

                                            val minSpan = 0.14f
                                            var prevPos = down.position
                                            do {
                                                val event = awaitPointerEvent()
                                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                                if (!change.pressed) break
                                                val dx = (change.position.x - prevPos.x) / w
                                                val dy = (change.position.y - prevPos.y) / h
                                                prevPos = change.position
                                                change.consume()

                                                when (handle) {
                                                    CropHandle.TOP_LEFT -> {
                                                        left = (curLeft + dx).coerceIn(0f, curRight - minSpan)
                                                        top = (curTop + dy).coerceIn(0f, curBottom - minSpan)
                                                    }
                                                    CropHandle.TOP_RIGHT -> {
                                                        right = (curRight + dx).coerceIn(curLeft + minSpan, 1f)
                                                        top = (curTop + dy).coerceIn(0f, curBottom - minSpan)
                                                    }
                                                    CropHandle.BOTTOM_LEFT -> {
                                                        left = (curLeft + dx).coerceIn(0f, curRight - minSpan)
                                                        bottom = (curBottom + dy).coerceIn(curTop + minSpan, 1f)
                                                    }
                                                    CropHandle.BOTTOM_RIGHT -> {
                                                        right = (curRight + dx).coerceIn(curLeft + minSpan, 1f)
                                                        bottom = (curBottom + dy).coerceIn(curTop + minSpan, 1f)
                                                    }
                                                    CropHandle.LEFT -> {
                                                        left = (curLeft + dx).coerceIn(0f, curRight - minSpan)
                                                    }
                                                    CropHandle.RIGHT -> {
                                                        right = (curRight + dx).coerceIn(curLeft + minSpan, 1f)
                                                    }
                                                    CropHandle.TOP -> {
                                                        top = (curTop + dy).coerceIn(0f, curBottom - minSpan)
                                                    }
                                                    CropHandle.BOTTOM -> {
                                                        bottom = (curBottom + dy).coerceIn(curTop + minSpan, 1f)
                                                    }
                                                    CropHandle.MOVE -> {
                                                        val boxW = curRight - curLeft
                                                        val boxH = curBottom - curTop
                                                        val nl = (curLeft + dx).coerceIn(0f, 1f - boxW)
                                                        val nt = (curTop + dy).coerceIn(0f, 1f - boxH)
                                                        left = nl
                                                        right = nl + boxW
                                                        top = nt
                                                        bottom = nt + boxH
                                                    }
                                                }
                                            } while (event.changes.any { it.pressed })
                                        }
                                    }
                            ) {
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val cw = size.width
                                    val ch = size.height
                                    val colorFilter = if (abs(brightness) >= 0.5f || abs(contrast - 1f) >= 0.01f) {
                                        val t = (1f - contrast) * 128f + brightness
                                        ColorFilter.colorMatrix(
                                            ColorMatrix(
                                                floatArrayOf(
                                                    contrast, 0f, 0f, 0f, t,
                                                    0f, contrast, 0f, 0f, t,
                                                    0f, 0f, contrast, 0f, t,
                                                    0f, 0f, 0f, 1f, 0f
                                                )
                                            )
                                        )
                                    } else null

                                    drawImage(
                                        image = img,
                                        dstOffset = IntOffset.Zero,
                                        dstSize = IntSize(cw.toInt().coerceAtLeast(1), ch.toInt().coerceAtLeast(1)),
                                        colorFilter = colorFilter
                                    )

                                    val lx = left * cw
                                    val ty = top * ch
                                    val rx = right * cw
                                    val by = bottom * ch
                                    val bw = (rx - lx).coerceAtLeast(1f)
                                    val bh = (by - ty).coerceAtLeast(1f)

                                    // 4 dark scrim rectangles outside the crop window
                                    val scrim = Color(0xB3000000)
                                    if (ty > 0f) drawRect(scrim, Offset.Zero, Size(cw, ty))
                                    if (by < ch) drawRect(scrim, Offset(0f, by), Size(cw, ch - by))
                                    if (lx > 0f) drawRect(scrim, Offset(0f, ty), Size(lx, bh))
                                    if (rx < cw) drawRect(scrim, Offset(rx, ty), Size(cw - rx, bh))

                                    // Rule-of-thirds interior guides
                                    val guideColor = Color(0x55FFFFFF)
                                    drawLine(guideColor, Offset(lx + bw / 3f, ty), Offset(lx + bw / 3f, by), strokeWidth = 1.5f)
                                    drawLine(guideColor, Offset(lx + 2f * bw / 3f, ty), Offset(lx + 2f * bw / 3f, by), strokeWidth = 1.5f)
                                    drawLine(guideColor, Offset(lx, ty + bh / 3f), Offset(rx, ty + bh / 3f), strokeWidth = 1.5f)
                                    drawLine(guideColor, Offset(lx, ty + 2f * bh / 3f), Offset(rx, ty + 2f * bh / 3f), strokeWidth = 1.5f)

                                    // Crisp crop box border
                                    drawRect(
                                        color = Color.White,
                                        topLeft = Offset(lx, ty),
                                        size = Size(bw, bh),
                                        style = Stroke(width = 3f)
                                    )

                                    // Bold L-shaped orange corner brackets
                                    val arm = (minOf(bw, bh) * 0.16f).coerceIn(20f, 44f)
                                    val cornerStroke = 8f
                                    // Top-Left
                                    drawLine(AccentOrange, Offset(lx, ty), Offset(lx + arm, ty), cornerStroke, StrokeCap.Round)
                                    drawLine(AccentOrange, Offset(lx, ty), Offset(lx, ty + arm), cornerStroke, StrokeCap.Round)
                                    // Top-Right
                                    drawLine(AccentOrange, Offset(rx, ty), Offset(rx - arm, ty), cornerStroke, StrokeCap.Round)
                                    drawLine(AccentOrange, Offset(rx, ty), Offset(rx, ty + arm), cornerStroke, StrokeCap.Round)
                                    // Bottom-Left
                                    drawLine(AccentOrange, Offset(lx, by), Offset(lx + arm, by), cornerStroke, StrokeCap.Round)
                                    drawLine(AccentOrange, Offset(lx, by), Offset(lx, by - arm), cornerStroke, StrokeCap.Round)
                                    // Bottom-Right
                                    drawLine(AccentOrange, Offset(rx, by), Offset(rx - arm, by), cornerStroke, StrokeCap.Round)
                                    drawLine(AccentOrange, Offset(rx, by), Offset(rx, by - arm), cornerStroke, StrokeCap.Round)

                                    // Mid-edge grab pills (makes trimming a single side super easy!)
                                    val pill = (minOf(bw, bh) * 0.11f).coerceIn(14f, 32f)
                                    val midX = (lx + rx) * 0.5f
                                    val midY = (ty + by) * 0.5f
                                    drawLine(AccentCyan, Offset(midX - pill, ty), Offset(midX + pill, ty), 7f, StrokeCap.Round)
                                    drawLine(AccentCyan, Offset(midX - pill, by), Offset(midX + pill, by), 7f, StrokeCap.Round)
                                    drawLine(AccentCyan, Offset(lx, midY - pill), Offset(lx, midY + pill), 7f, StrokeCap.Round)
                                    drawLine(AccentCyan, Offset(rx, midY - pill), Offset(rx, midY + pill), 7f, StrokeCap.Round)
                                }
                            }
                        }
                    }
                }

            }
        }
    }
}
