package com.betalab.app.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.betalab.app.ik.IkSolver
import com.betalab.app.ik.LimbSolution
import com.betalab.app.model.*
import com.betalab.app.ui.components.drawSelectableWallOverlay
import com.betalab.app.ui.components.drawWallWithHighlightedHolds
import com.betalab.app.ui.components.isPointInContour
import com.betalab.app.ui.components.parseHoldColor
import com.betalab.app.ui.theme.*
import com.betalab.app.viewmodel.DetectionUiState
import com.betalab.app.viewmodel.ScanPickerMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.round

@Composable
fun SimulationScreen(
    route: ClimbingRoute?,
    profile: ClimberProfile,
    detectionState: DetectionUiState,
    loadWallBitmap: (String) -> Bitmap?,
    onAddHoldSmart: (routeId: String, x: Float, y: Float, featureMode: Boolean, onResult: (Hold?) -> Unit) -> Unit,
    onUpdateHold: (routeId: String, Hold) -> Unit,
    onDeleteHold: (routeId: String, holdId: String) -> Unit,
    onUpdatePoseFrame: (routeId: String, frameIndex: Int, PoseFrame) -> Unit,
    onAddPoseFrame: (routeId: String, PoseFrame) -> Unit,
    onDeletePoseFrame: (routeId: String, frameIndex: Int) -> Unit,
    onUpdateMannequinScale: (routeId: String, Float) -> Unit,
    onRecalibrateMannequin: (routeId: String, onDone: (String) -> Unit) -> Unit,
    onAttachImage: (routeId: String, Uri) -> Unit,
    onAttachVideo: (routeId: String, Uri) -> Unit,
    onScanRoutes: (routeId: String, imageUri: String) -> Unit,
    onScanWallFeatures: (routeId: String, imageUri: String) -> Unit,
    onScanFlashAllHolds: (routeId: String, imageUri: String) -> Unit,
    onDetectFeatureAtPointForPicker: (imageUri: String, x: Float, y: Float, onResult: (Hold?) -> Unit) -> Unit,
    onApplyDetectedCandidate: (routeId: String, DetectedRouteCandidate, List<Hold>) -> Unit,
    onApplySelectedFeatures: (routeId: String, List<Hold>) -> Unit,
    onApplyFlashSelectedHolds: (routeId: String, List<Hold>) -> Unit,
    onDismissDetectionPicker: () -> Unit,
    onExtractVideoFrame: (routeId: String, videoUri: String, posMs: Long, onResult: (Boolean) -> Unit) -> Unit
) {
    if (route == null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("בחר מסלול מלשונית המסלולים כדי להתחיל", color = TextSecondary)
        }
        return
    }

    val wallImageBitmap by produceState<ImageBitmap?>(initialValue = null, key1 = route.imageUri) {
        val uri = route.imageUri
        value = if (uri != null) {
            withContext(Dispatchers.IO) {
                loadWallBitmap(uri)?.asImageBitmap()
            }
        } else null
    }

    var activeSubTab by remember { mutableIntStateOf(0) }
    var spotlightMode by remember(route.id) { mutableStateOf(true) }
    var bgDimFactor by remember(route.id) { mutableFloatStateOf(0.45f) }
    val subTabs = listOf("אחיזות והערות", "דמות ומנח גוף", "וידאו ופריימים")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(SurfaceDark)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    route.name,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                    maxLines = 1
                )
                Text(
                    "${route.location} • ${route.grade} • שיפוע ${route.wallAngleDeg}°",
                    fontSize = 12.sp,
                    color = TextSecondary
                )
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = AccentOrange.copy(alpha = 0.2f)
            ) {
                Text(
                    route.grade,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    color = AccentOrange,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        }

        TabRow(
            selectedTabIndex = activeSubTab,
            containerColor = SurfaceDark,
            contentColor = AccentOrange
        ) {
            subTabs.forEachIndexed { index, title ->
                Tab(
                    selected = activeSubTab == index,
                    onClick = { activeSubTab = index },
                    text = {
                        Text(
                            title,
                            fontSize = 13.sp,
                            fontWeight = if (activeSubTab == index) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                )
            }
        }

        when (activeSubTab) {
            0 -> HoldsEditorTab(
                route = route,
                wallImageBitmap = wallImageBitmap,
                spotlightMode = spotlightMode,
                bgDimFactor = bgDimFactor,
                isScanning = detectionState.isScanning && detectionState.routeId == route.id,
                onToggleSpotlight = { spotlightMode = !spotlightMode },
                onChangeDimFactor = { bgDimFactor = it },
                onAddHoldSmart = { x, y, featMode, cb -> onAddHoldSmart(route.id, x, y, featMode, cb) },
                onUpdateHold = { onUpdateHold(route.id, it) },
                onDeleteHold = { onDeleteHold(route.id, it) },
                onAttachImage = { onAttachImage(route.id, it) },
                onScanRoutes = { uri -> onScanRoutes(route.id, uri) },
                onScanFeatures = { uri -> onScanWallFeatures(route.id, uri) },
                onScanFlashAll = { uri -> onScanFlashAllHolds(route.id, uri) }
            )
            1 -> MannequinPoseTab(
                route = route,
                wallImageBitmap = wallImageBitmap,
                spotlightMode = spotlightMode,
                bgDimFactor = bgDimFactor,
                profile = profile,
                onUpdatePoseFrame = { idx, pf -> onUpdatePoseFrame(route.id, idx, pf) },
                onAddPoseFrame = { pf -> onAddPoseFrame(route.id, pf) },
                onDeletePoseFrame = { idx -> onDeletePoseFrame(route.id, idx) },
                onUpdateMannequinScale = { scale -> onUpdateMannequinScale(route.id, scale) },
                onRecalibrate = { cb -> onRecalibrateMannequin(route.id, cb) }
            )
            2 -> VideoAnalysisTab(
                route = route,
                onAttachVideo = { onAttachVideo(route.id, it) },
                onExtractFrame = { uri, posMs, cb ->
                    onExtractVideoFrame(route.id, uri, posMs) { ok ->
                        cb(ok)
                        if (ok) activeSubTab = 0
                    }
                }
            )
        }
    }

    // Scanning overlay dialog
    if (detectionState.isScanning && detectionState.routeId == route.id) {
        AlertDialog(
            onDismissRequest = {},
            containerColor = SurfaceDark,
            title = { Text("מנתח את התמונה...", fontWeight = FontWeight.Bold) },
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    CircularProgressIndicator(color = AccentOrange, modifier = Modifier.size(28.dp))
                    Text(
                        detectionState.scanningMessage.ifBlank { "מזהה אחיזות וקווי מתאר אמיתיים..." },
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                }
            },
            confirmButton = {}
        )
    }

    // Mode-specific picker dialogs
    if (detectionState.routeId == route.id && !detectionState.isScanning) {
        when (detectionState.pickerMode) {
            ScanPickerMode.COLOR_ROUTES -> {
                DetectedRoutesPickerDialog(
                    wallImageBitmap = wallImageBitmap,
                    candidates = detectionState.candidates,
                    detectedFeatures = detectionState.detectedFeatures,
                    scaleHint = detectionState.scaleEstimate?.clueSummaryHe,
                    errorMessage = detectionState.errorMessage,
                    onDismiss = onDismissDetectionPicker,
                    onSwitchToFlashMode = {
                        route.imageUri?.let { onScanFlashAllHolds(route.id, it) }
                    },
                    onSelectCandidate = { cand, extraFeats ->
                        spotlightMode = true
                        onApplyDetectedCandidate(route.id, cand, extraFeats)
                    }
                )
            }
            ScanPickerMode.WALL_FEATURES -> {
                FeaturesPickerDialog(
                    wallImageBitmap = wallImageBitmap,
                    existingHolds = route.holds,
                    detectedFeatures = detectionState.detectedFeatures,
                    errorMessage = detectionState.errorMessage,
                    onTapDetectFeature = { nx, ny, cb ->
                        val uri = route.imageUri
                        if (uri != null) {
                            onDetectFeatureAtPointForPicker(uri, nx, ny, cb)
                        } else cb(null)
                    },
                    onDismiss = onDismissDetectionPicker,
                    onConfirm = { chosen ->
                        spotlightMode = true
                        onApplySelectedFeatures(route.id, chosen)
                    }
                )
            }
            ScanPickerMode.FLASH_ALL_HOLDS -> {
                FlashAllHoldsPickerDialog(
                    wallImageBitmap = wallImageBitmap,
                    allDetectedHolds = detectionState.allWallHolds,
                    errorMessage = detectionState.errorMessage,
                    onDismiss = onDismissDetectionPicker,
                    onConfirm = { chosen ->
                        spotlightMode = true
                        onApplyFlashSelectedHolds(route.id, chosen)
                    }
                )
            }
            ScanPickerMode.NONE -> Unit
        }
    }
}

// =====================================================================
// DIALOG 1: COLOR-GROUPED ROUTES PICKER (Default) + Optional Features Toggle
// =====================================================================
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DetectedRoutesPickerDialog(
    wallImageBitmap: ImageBitmap?,
    candidates: List<DetectedRouteCandidate>,
    detectedFeatures: List<Hold>,
    scaleHint: String?,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onSwitchToFlashMode: () -> Unit,
    onSelectCandidate: (DetectedRouteCandidate, List<Hold>) -> Unit
) {
    var selectedIdx by remember(candidates) { mutableIntStateOf(0) }
    var includeDetectedFeatures by remember(candidates) { mutableStateOf(false) }
    val activeCandidate = candidates.getOrNull(selectedIdx)
    val previewAspect = remember(wallImageBitmap) {
        if (wallImageBitmap != null && wallImageBitmap.height > 0) {
            (wallImageBitmap.width.toFloat() / wallImageBitmap.height.toFloat()).coerceIn(0.45f, 2.0f)
        } else 0.75f
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceDark,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = AccentOrange)
                Text(
                    text = if (candidates.isNotEmpty()) {
                        "זוהו ${candidates.size} מסלולים בתמונה"
                    } else {
                        "תוצאות זיהוי אוטומטי"
                    },
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (candidates.isEmpty()) {
                    Text(
                        errorMessage ?: "לא זוהו מסלולים צבעוניים מובהקים בתמונה.",
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                    OutlinedButton(
                        onClick = onSwitchToFlashMode,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.FlashOn, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("נסה מצב Flash (כל האחיזות בקיר)", fontSize = 12.sp)
                    }
                } else {
                    Text(
                        "בחר את צבע המסלול הרלוונטי — האחיזות האמיתיות שלו יודגשו על רקע אפור:",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        candidates.forEachIndexed { idx, cand ->
                            val isSelected = idx == selectedIdx
                            FilterChip(
                                selected = isSelected,
                                onClick = { selectedIdx = idx },
                                leadingIcon = {
                                    Box(
                                        modifier = Modifier
                                            .size(14.dp)
                                            .clip(CircleShape)
                                            .background(parseHoldColor(cand.colorHex))
                                            .border(1.dp, Color.White.copy(alpha = 0.7f), CircleShape)
                                    )
                                },
                                label = {
                                    Text(
                                        "${cand.colorNameHe} (${cand.holds.size})",
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                }
                            )
                        }
                    }

                    // Optional wall features checkbox (off by default — add only if needed)
                    if (detectedFeatures.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(SurfaceElevated)
                                .clickable { includeDetectedFeatures = !includeDetectedFeatures }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = includeDetectedFeatures,
                                onCheckedChange = { includeDetectedFeatures = it }
                            )
                            Text(
                                "צרף גם ${detectedFeatures.size} פיצ׳רים (ווליומים) שזוהו",
                                fontSize = 12.sp,
                                color = TextPrimary
                            )
                        }
                    }

                    if (activeCandidate != null) {
                        val previewHolds = if (includeDetectedFeatures) {
                            activeCandidate.holds + detectedFeatures
                        } else {
                            activeCandidate.holds
                        }
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .heightIn(max = 290.dp)
                                    .aspectRatio(previewAspect)
                                    .clip(RoundedCornerShape(14.dp))
                                    .border(1.5.dp, parseHoldColor(activeCandidate.colorHex), RoundedCornerShape(14.dp))
                            ) {
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    drawWallWithHighlightedHolds(
                                        wallBitmap = wallImageBitmap,
                                        holds = previewHolds,
                                        selectedHoldId = null,
                                        spotlightMode = true,
                                        showStepBadges = true,
                                        bgDimFactor = 0.42f
                                    )
                                }
                            }
                        }

                        if (!scaleHint.isNullOrBlank()) {
                            Text(
                                "כיול דמות: $scaleHint",
                                color = AccentCyan,
                                fontSize = 11.sp
                            )
                        }

                        TextButton(
                            onClick = onSwitchToFlashMode,
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        ) {
                            Icon(Icons.Rounded.FlashOn, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("או עבור לבחירה ידנית (מצב Flash)", fontSize = 12.sp)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (activeCandidate != null) {
                Button(
                    onClick = {
                        onSelectCandidate(
                            activeCandidate,
                            if (includeDetectedFeatures) detectedFeatures else emptyList()
                        )
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentOrange)
                ) {
                    Text(
                        "בחר מסלול ${activeCandidate.colorNameHe}",
                        color = Color(0xFF1A0D06),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(if (candidates.isEmpty()) "הבנתי" else "ביטול")
            }
        }
    )
}

// =====================================================================
// DIALOG 2: WALL FEATURES / VOLUMES PICKER (On-Demand)
// =====================================================================
@Composable
private fun FeaturesPickerDialog(
    wallImageBitmap: ImageBitmap?,
    existingHolds: List<Hold>,
    detectedFeatures: List<Hold>,
    errorMessage: String?,
    onTapDetectFeature: (Float, Float, (Hold?) -> Unit) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (List<Hold>) -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val hitRadiusPx = with(density) { 40.dp.toPx() }
    var selectedOrder by remember { mutableStateOf(emptyList<String>()) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val currentFeatures by rememberUpdatedState(detectedFeatures)

    val previewAspect = remember(wallImageBitmap) {
        if (wallImageBitmap != null && wallImageBitmap.height > 0) {
            (wallImageBitmap.width.toFloat() / wallImageBitmap.height.toFloat()).coerceIn(0.45f, 2.0f)
        } else 0.75f
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceDark,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.ChangeHistory, contentDescription = null, tint = AccentAmber)
                Text("בחירת פיצ׳רים (ווליומים)", fontWeight = FontWeight.Bold, fontSize = 17.sp)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    if (detectedFeatures.isNotEmpty()) {
                        "זוהו ${detectedFeatures.size} פיצ׳רים. לחץ על פיצ׳ר מסומן כדי לבחור/לבטל, או לחיצה ארוכה על פיצ׳ר אחר בקיר כדי לזהות גם אותו:"
                    } else {
                        errorMessage ?: "לחץ על פיצ׳ר (ווליום עץ/קיר) בתמונה כדי לזהות ולהבליט אותו:"
                    },
                    color = TextSecondary,
                    fontSize = 12.sp
                )

                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .heightIn(max = 320.dp)
                            .aspectRatio(previewAspect)
                            .clip(RoundedCornerShape(14.dp))
                            .border(1.5.dp, AccentAmber, RoundedCornerShape(14.dp))
                            .onSizeChanged { canvasSize = it }
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onTap = { tap ->
                                        if (canvasSize.width == 0 || canvasSize.height == 0) return@detectTapGestures
                                        val nx = tap.x / canvasSize.width
                                        val ny = tap.y / canvasSize.height
                                        val hit = currentFeatures.firstOrNull { f ->
                                            f.contour.size >= 3 && isPointInContour(nx, ny, f.contour)
                                        } ?: currentFeatures.minByOrNull { f ->
                                            hypot((f.x - nx) * canvasSize.width, (f.y - ny) * canvasSize.height)
                                        }?.takeIf { f ->
                                            hypot((f.x - nx) * canvasSize.width, (f.y - ny) * canvasSize.height) < hitRadiusPx
                                        }
                                        if (hit != null) {
                                            selectedOrder = if (hit.id in selectedOrder) selectedOrder - hit.id else selectedOrder + hit.id
                                        } else {
                                            // Tap on an undetected feature -> segment it right here!
                                            onTapDetectFeature(nx, ny) { added ->
                                                if (added != null) {
                                                    selectedOrder = selectedOrder + added.id
                                                } else {
                                                    Toast.makeText(
                                                        context,
                                                        "לא זוהה פיצ׳ר ברור בנקודה זו — נסה במרכז הווליום",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                            }
                                        }
                                    }
                                )
                            }
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            drawSelectableWallOverlay(
                                wallBitmap = wallImageBitmap,
                                existingHolds = existingHolds,
                                candidateHolds = detectedFeatures,
                                selectedOrder = selectedOrder
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "נבחרו ${selectedOrder.size} פיצ׳רים",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = AccentAmber
                    )
                    if (detectedFeatures.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                selectedOrder = if (selectedOrder.size == detectedFeatures.size) {
                                    emptyList()
                                } else {
                                    detectedFeatures.map { it.id }
                                }
                            }
                        ) {
                            Text(if (selectedOrder.size == detectedFeatures.size) "נקה הכל" else "בחר הכל", fontSize = 12.sp)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { val map = detectedFeatures.associateBy { it.id }; onConfirm(selectedOrder.mapNotNull { map[it] }) },
                enabled = selectedOrder.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = AccentAmber)
            ) {
                Text(
                    "הוסף (${selectedOrder.size}) למסלול",
                    color = Color(0xFF1A0D06),
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("ביטול") }
        }
    )
}

// =====================================================================
// DIALOG 3: FLASH MODE — ALL HOLDS ON WALL INTERACTIVE PICKER (Opt-In)
// =====================================================================
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FlashAllHoldsPickerDialog(
    wallImageBitmap: ImageBitmap?,
    allDetectedHolds: List<Hold>,
    errorMessage: String?,
    onDismiss: () -> Unit,
    onConfirm: (List<Hold>) -> Unit
) {
    val density = LocalDensity.current
    val hitRadiusPx = with(density) { 34.dp.toPx() }
    var showFeatures by remember { mutableStateOf(true) }
    var selectedOrder by remember(allDetectedHolds) { mutableStateOf(emptyList<String>()) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    val visibleCandidates = remember(allDetectedHolds, showFeatures) {
        if (showFeatures) allDetectedHolds else allDetectedHolds.filterNot { it.isWallFeature }
    }
    val currentVisible by rememberUpdatedState(visibleCandidates)
    
    val previewAspect = remember(wallImageBitmap) {
        if (wallImageBitmap != null && wallImageBitmap.height > 0) {
            (wallImageBitmap.width.toFloat() / wallImageBitmap.height.toFloat()).coerceIn(0.45f, 2.0f)
        } else 0.75f
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SurfaceDark,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Rounded.FlashOn, contentDescription = null, tint = AccentCyan)
                Text("מצב Flash — בחירת אחיזות מהקיר", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (allDetectedHolds.isEmpty()) {
                    Text(
                        errorMessage ?: "לא זוהו אחיזות בקיר.",
                        color = TextSecondary,
                        fontSize = 13.sp
                    )
                } else {
                    Text(
                        "זוהו ${visibleCandidates.size} אחיזות. לחץ על כל אחיזה ששייכת למסלול שלך לפי הסדר:",
                        color = TextSecondary,
                        fontSize = 12.sp
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = showFeatures,
                            onClick = { showFeatures = !showFeatures },
                            label = { Text("הצג פיצ׳רים (ווליומים)", fontSize = 11.sp) }
                        )
                        if (selectedOrder.isNotEmpty()) {
                            TextButton(onClick = { selectedOrder = emptyList() }) {
                                Text("נקה (${selectedOrder.size})", fontSize = 12.sp, color = DangerRed)
                            }
                        }
                    }

                    Box(
                        modifier = Modifier.fillMaxWidth(),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .heightIn(max = 330.dp)
                                .aspectRatio(previewAspect)
                                .clip(RoundedCornerShape(14.dp))
                                .border(1.5.dp, AccentCyan, RoundedCornerShape(14.dp))
                                .onSizeChanged { canvasSize = it }
                                .pointerInput(Unit) {
                                    detectTapGestures(
                                        onTap = { tap ->
                                            if (canvasSize.width == 0 || canvasSize.height == 0) return@detectTapGestures
                                            val nx = tap.x / canvasSize.width
                                            val ny = tap.y / canvasSize.height
                                            // Prefer small plastic holds over large background volumes when overlapping
                                            val contourHits = currentVisible.filter { h ->
                                                h.contour.size >= 3 && isPointInContour(nx, ny, h.contour)
                                            }
                                            val hit = contourHits.firstOrNull { !it.isWallFeature }
                                                ?: contourHits.firstOrNull()
                                                ?: currentVisible.minByOrNull { h ->
                                                    hypot((h.x - nx) * canvasSize.width, (h.y - ny) * canvasSize.height)
                                                }?.takeIf { h ->
                                                    hypot((h.x - nx) * canvasSize.width, (h.y - ny) * canvasSize.height) < hitRadiusPx
                                                }

                                            if (hit != null) {
                                                selectedOrder = if (hit.id in selectedOrder) {
                                                    selectedOrder - hit.id
                                                } else {
                                                    selectedOrder + hit.id
                                                }
                                            }
                                        }
                                    )
                                }
                        ) {
                            Canvas(modifier = Modifier.fillMaxSize()) {
                                drawSelectableWallOverlay(
                                    wallBitmap = wallImageBitmap,
                                    existingHolds = emptyList(),
                                    candidateHolds = visibleCandidates,
                                    selectedOrder = selectedOrder
                                )
                            }
                        }
                    }

                    Text(
                        "נבחרו ${selectedOrder.size} אחיזות מתוך ${visibleCandidates.size}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = AccentCyan
                    )
                }
            }
        },
        confirmButton = {
            if (allDetectedHolds.isNotEmpty()) {
                Button(
                    onClick = {
                        val map = allDetectedHolds.associateBy { it.id }
                        val ordered = selectedOrder.mapNotNull { map[it] }
                        onConfirm(ordered)
                    },
                    enabled = selectedOrder.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = AccentOrange)
                ) {
                    Text(
                        "שמור (${selectedOrder.size} אחיזות)",
                        color = Color(0xFF1A0D06),
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("ביטול") }
        }
    )
}

// =====================================================================
// SUB-TAB 1: REAL-SHAPE SPOTLIGHT HOLDS, FEATURES & FLASH MODE
// =====================================================================
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HoldsEditorTab(
    route: ClimbingRoute,
    wallImageBitmap: ImageBitmap?,
    spotlightMode: Boolean,
    bgDimFactor: Float,
    isScanning: Boolean,
    onToggleSpotlight: () -> Unit,
    onChangeDimFactor: (Float) -> Unit,
    onAddHoldSmart: (Float, Float, Boolean, (Hold?) -> Unit) -> Unit,
    onUpdateHold: (Hold) -> Unit,
    onDeleteHold: (String) -> Unit,
    onAttachImage: (Uri) -> Unit,
    onScanRoutes: (String) -> Unit,
    onScanFeatures: (String) -> Unit,
    onScanFlashAll: (String) -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val hitRadiusPx = with(density) { 34.dp.toPx() }

    var isEditMode by remember(route.id) { mutableStateOf(false) }
    var featureWandMode by remember(route.id) { mutableStateOf(false) }
    var selectedHoldId by remember(route.id) { mutableStateOf<String?>(null) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var draggingHoldId by remember(route.id) { mutableStateOf<String?>(null) }

    val scrollState = rememberScrollState()
    val selectedHold = route.holds.firstOrNull { it.id == selectedHoldId }
    val currentHolds by rememberUpdatedState(route.holds)
    val currentEditMode by rememberUpdatedState(isEditMode)
    val currentFeatureWand by rememberUpdatedState(featureWandMode)

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) onAttachImage(uri) }

    val wallAspectRatio = remember(wallImageBitmap) {
        if (wallImageBitmap != null && wallImageBitmap.height > 0) {
            (wallImageBitmap.width.toFloat() / wallImageBitmap.height.toFloat()).coerceIn(0.45f, 1.8f)
        } else 0.75f
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState, enabled = draggingHoldId == null)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Primary Action Bar: Photo + Auto-Detect Color Routes
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = { imagePicker.launch(arrayOf("image/*")) },
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Rounded.Image, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (route.imageUri != null) "החלף תמונה" else "העלה תמונת קיר", fontSize = 12.sp)
            }

            if (route.imageUri != null) {
                Button(
                    onClick = { onScanRoutes(route.imageUri) },
                    enabled = !isScanning,
                    colors = ButtonDefaults.buttonColors(containerColor = AccentOrange),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier.weight(1.25f)
                ) {
                    Icon(
                        Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        tint = Color(0xFF1A0D06),
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "זהה מסלולים בתמונה",
                        color = Color(0xFF1A0D06),
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }
            }
        }

        // Secondary Vision & Mode Chips (Features, Opt-in Flash All-Holds, Edit/Wand, Spotlight)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (route.imageUri != null) {
                AssistChip(
                    onClick = { onScanFeatures(route.imageUri) },
                    enabled = !isScanning,
                    leadingIcon = {
                        Icon(
                            Icons.Rounded.ChangeHistory,
                            contentDescription = null,
                            tint = AccentAmber,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = { Text("+ פיצ׳רים (ווליומים)", fontSize = 12.sp) }
                )

                AssistChip(
                    onClick = { onScanFlashAll(route.imageUri) },
                    enabled = !isScanning,
                    leadingIcon = {
                        Icon(
                            Icons.Rounded.FlashOn,
                            contentDescription = null,
                            tint = AccentCyan,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    label = { Text("מצב Flash (כל הקיר)", fontSize = 12.sp) }
                )
            }

            FilterChip(
                selected = isEditMode,
                onClick = {
                    isEditMode = !isEditMode
                    if (!isEditMode) featureWandMode = false
                },
                leadingIcon = {
                    Icon(
                        if (isEditMode) Icons.Rounded.AutoFixHigh else Icons.Rounded.Visibility,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                },
                label = {
                    Text(
                        if (isEditMode) "עריכה / מטה קסם" else "מצב צפייה",
                        fontSize = 12.sp
                    )
                }
            )

            if (isEditMode && route.imageUri != null) {
                FilterChip(
                    selected = featureWandMode,
                    onClick = { featureWandMode = !featureWandMode },
                    label = {
                        Text(
                            if (featureWandMode) "סוג מטה: פיצ׳ר גדול" else "סוג מטה: אחיזה רגילה",
                            fontSize = 12.sp
                        )
                    }
                )
            }

            if (route.imageUri != null) {
                FilterChip(
                    selected = spotlightMode,
                    onClick = onToggleSpotlight,
                    leadingIcon = {
                        Icon(Icons.Rounded.Contrast, contentDescription = null, modifier = Modifier.size(16.dp))
                    },
                    label = {
                        Text(
                            if (spotlightMode) "הבלטה (אפור)" else "תמונה רגילה",
                            fontSize = 12.sp
                        )
                    }
                )
            }
        }

        // Interactive wall canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(wallAspectRatio)
                .clip(RoundedCornerShape(16.dp))
                .border(
                    width = if (isEditMode) 2.dp else 1.dp,
                    color = when {
                        isEditMode && featureWandMode -> AccentAmber
                        isEditMode -> AccentOrange
                        else -> BorderSubtle
                    },
                    shape = RoundedCornerShape(16.dp)
                )
                .onSizeChanged { canvasSize = it }
                .pointerInput(route.id) {
                    detectTapGestures(
                        onTap = { tap ->
                            if (canvasSize.width == 0 || canvasSize.height == 0) return@detectTapGestures
                            val nx = tap.x / canvasSize.width
                            val ny = tap.y / canvasSize.height

                            val contourHits = currentHolds.filter { h ->
                                h.contour.size >= 3 && isPointInContour(nx, ny, h.contour)
                            }
                            val contourHit = contourHits.firstOrNull { !it.isWallFeature } ?: contourHits.firstOrNull()
                            val hit = contourHit ?: currentHolds.minByOrNull { h ->
                                hypot((h.x - nx) * canvasSize.width, (h.y - ny) * canvasSize.height)
                            }?.takeIf { h ->
                                hypot((h.x - nx) * canvasSize.width, (h.y - ny) * canvasSize.height) < hitRadiusPx
                            }

                            if (hit != null) {
                                selectedHoldId = hit.id
                            } else if (currentEditMode) {
                                onAddHoldSmart(nx, ny, currentFeatureWand) { created ->
                                    if (created != null) {
                                        selectedHoldId = created.id
                                    } else {
                                        Toast.makeText(
                                            context,
                                            "לא זוהתה אחיזה ברורה כאן — נסה ללחוץ במרכז האחיזה",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            } else {
                                selectedHoldId = null
                            }
                        },
                        onLongPress = { pos ->
                            if (canvasSize.width == 0 || canvasSize.height == 0) return@detectTapGestures
                            val nx = pos.x / canvasSize.width
                            val ny = pos.y / canvasSize.height
                            val existing = currentHolds.firstOrNull { h ->
                                h.contour.size >= 3 && isPointInContour(nx, ny, h.contour)
                            } ?: currentHolds.minByOrNull { h ->
                                hypot((h.x - nx) * canvasSize.width, (h.y - ny) * canvasSize.height)
                            }?.takeIf { h ->
                                hypot((h.x - nx) * canvasSize.width, (h.y - ny) * canvasSize.height) < hitRadiusPx
                            }
                            if (existing != null) {
                                selectedHoldId = existing.id
                                isEditMode = true
                            } else {
                                onAddHoldSmart(nx, ny, currentFeatureWand) { created ->
                                    if (created != null) {
                                        selectedHoldId = created.id
                                        isEditMode = true
                                    } else {
                                        Toast.makeText(
                                            context,
                                            "לא זוהתה אחיזה ברורה כאן — לחץ במרכז האחיזה",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            }
                        }
                    )
                }
                .pointerInput(route.id, isEditMode) {
                    if (!isEditMode) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (canvasSize.width == 0 || canvasSize.height == 0) return@awaitEachGesture
                        val hit = currentHolds
                            .filter { it.contour.isEmpty() }
                            .minByOrNull { h ->
                                hypot(h.x * canvasSize.width - down.position.x, h.y * canvasSize.height - down.position.y)
                            }?.takeIf { h ->
                                hypot(h.x * canvasSize.width - down.position.x, h.y * canvasSize.height - down.position.y) < hitRadiusPx * 1.15f
                            } ?: return@awaitEachGesture

                        draggingHoldId = hit.id
                        selectedHoldId = hit.id
                        try {
                            drag(down.id) { change ->
                                change.consume()
                                val hold = currentHolds.firstOrNull { it.id == hit.id } ?: return@drag
                                val nextX = (change.position.x / canvasSize.width).coerceIn(0.04f, 0.96f)
                                val nextY = (change.position.y / canvasSize.height).coerceIn(0.04f, 0.96f)
                                onUpdateHold(hold.copy(x = nextX, y = nextY))
                            }
                        } finally {
                            draggingHoldId = null
                        }
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawWallWithHighlightedHolds(
                    wallBitmap = wallImageBitmap,
                    holds = route.holds,
                    selectedHoldId = selectedHoldId,
                    spotlightMode = spotlightMode,
                    showStepBadges = true,
                    bgDimFactor = bgDimFactor
                )
            }
        }

        if (route.imageUri != null && spotlightMode && route.holds.any { it.contour.size >= 3 }) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(SurfaceDark, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("בהירות רקע אפור:", fontSize = 12.sp, color = TextSecondary)
                Slider(
                    value = bgDimFactor,
                    onValueChange = onChangeDimFactor,
                    valueRange = 0.20f..0.85f,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(thumbColor = AccentCyan, activeTrackColor = AccentCyan)
                )
            }
        }

        if (selectedHold != null) {
            HoldDetailCard(
                hold = selectedHold,
                isEditMode = isEditMode,
                onEnableEdit = { isEditMode = true },
                onUpdate = onUpdateHold,
                onDelete = {
                    onDeleteHold(selectedHold.id)
                    selectedHoldId = null
                }
            )
        } else {
            Surface(
                color = SurfaceDark,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = when {
                        route.imageUri != null && isEditMode && featureWandMode ->
                            "מטה פיצ׳רים פעיל: לחץ במרכז ווליום/פיצ׳ר עץ בקיר כדי לחלץ ולהבליט אותו."
                        route.imageUri != null && isEditMode ->
                            "מטה קסם פעיל: לחץ על אחיזה כדי לחלץ את צורתה האמיתית, או בחר אחיזה קיימת לעריכה/מחיקה."
                        route.imageUri != null ->
                            "מצב צפייה: לחץ על אחיזה להערת Beta. להוספת ווליומים לחץ על '+ פיצ׳רים', או לחיצה ארוכה להוספת אחיזה."
                        isEditMode ->
                            "מצב עריכה: לחץ על הקיר להוספת אחיזה, או גרור אחיזה קיימת להזזה."
                        else ->
                            "העלה תמונת קיר לזיהוי אוטומטי של מסלולים ופיצ׳רים בצורתם האמיתית."
                    },
                    color = TextSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(14.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HoldDetailCard(
    hold: Hold,
    isEditMode: Boolean,
    onEnableEdit: () -> Unit,
    onUpdate: (Hold) -> Unit,
    onDelete: () -> Unit
) {
    val isRealContour = hold.contour.size >= 3
    Card(
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, BorderSubtle, RoundedCornerShape(16.dp))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(
                        "שלב ${hold.stepOrder} • ${hold.shape.labelHe} (${hold.role.labelHe})",
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        fontSize = 15.sp
                    )
                    Text(
                        when {
                            isRealContour && hold.isWallFeature -> "פיצ׳ר / ווליום קיר (${hold.contour.size} נקודות)"
                            isRealContour -> "מתאר אמיתי מהתמונה (${hold.contour.size} נקודות)"
                            else -> "קואורדינטות מנורמלות: X=${String.format(Locale.US, "%.2f", hold.x)}, Y=${String.format(Locale.US, "%.2f", hold.y)}"
                        },
                        fontSize = 11.sp,
                        color = when {
                            hold.isWallFeature -> AccentAmber
                            isRealContour -> AccentCyan
                            else -> TextSecondary
                        }
                    )
                }
                if (!isEditMode) {
                    Row {
                        TextButton(onClick = onEnableEdit) {
                            Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("ערוך")
                        }
                        IconButton(onClick = onDelete) {
                            Icon(Icons.Rounded.Delete, contentDescription = "הסר אחיזה", tint = DangerRed)
                        }
                    }
                } else {
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Rounded.Delete, contentDescription = "הסר אחיזה", tint = DangerRed)
                    }
                }
            }

            if (!isEditMode) {
                Text(
                    text = hold.note.ifBlank { "אין הערת Beta לאחיזה זו עדיין." },
                    color = TextPrimary,
                    fontSize = 14.sp
                )
            } else {
                OutlinedTextField(
                    value = hold.note,
                    onValueChange = { onUpdate(hold.copy(note = it)) },
                    label = { Text("הערת Beta לאחיזה") },
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 3
                )

                Text("תפקיד:", fontSize = 12.sp, color = TextSecondary)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HoldRole.entries.forEach { role ->
                        FilterChip(
                            selected = hold.role == role,
                            onClick = { onUpdate(hold.copy(role = role)) },
                            label = { Text(role.labelHe, fontSize = 12.sp) }
                        )
                    }
                }

                Text("סוג אחיזה:", fontSize = 12.sp, color = TextSecondary)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HoldShape.entries.forEach { shape ->
                        FilterChip(
                            selected = hold.shape == shape,
                            onClick = {
                                onUpdate(hold.copy(shape = shape, isWallFeature = shape == HoldShape.VOLUME))
                            },
                            label = { Text(shape.labelHe, fontSize = 12.sp) }
                        )
                    }
                }

                Text("צבע הדגשה:", fontSize = 12.sp, color = TextSecondary)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HoldColorPalette.forEach { (hex, _) ->
                        val c = parseHoldColor(hex)
                        val selected = hold.colorHex.equals(hex, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(c)
                                .border(
                                    width = if (selected) 3.dp else 1.dp,
                                    color = if (selected) Color.White else BorderSubtle,
                                    shape = CircleShape
                                )
                                .clickable { onUpdate(hold.copy(colorHex = hex)) }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("מספר צעד: ${hold.stepOrder}", fontSize = 13.sp, color = TextPrimary)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilledTonalIconButton(
                            onClick = { onUpdate(hold.copy(stepOrder = (hold.stepOrder - 1).coerceAtLeast(1))) },
                            modifier = Modifier.size(32.dp)
                        ) { Text("-", fontWeight = FontWeight.Bold) }
                        FilledTonalIconButton(
                            onClick = { onUpdate(hold.copy(stepOrder = hold.stepOrder + 1)) },
                            modifier = Modifier.size(32.dp)
                        ) { Text("+", fontWeight = FontWeight.Bold) }
                    }
                }

                if (!isRealContour) {
                    Text("סיבוב תבליט: ${hold.rotationDeg.toInt()}°", fontSize = 12.sp, color = TextSecondary)
                    Slider(
                        value = hold.rotationDeg,
                        onValueChange = { onUpdate(hold.copy(rotationDeg = it)) },
                        valueRange = -180f..180f
                    )

                    Text("גודל תבליט: ${String.format(Locale.US, "%.1f", hold.scale)}x", fontSize = 12.sp, color = TextSecondary)
                    Slider(
                        value = hold.scale,
                        onValueChange = { onUpdate(hold.copy(scale = it)) },
                        valueRange = 0.6f..1.8f
                    )
                }
            }
        }
    }
}

// =====================================================================
// SUB-TAB 2: CONTEXT-CALIBRATED 2-BONE IK MANNEQUIN + SIZE CONTROLS
// =====================================================================
private enum class DragJoint { HIP, LEFT_HAND, RIGHT_HAND, LEFT_FOOT, RIGHT_FOOT }

@Composable
private fun MannequinPoseTab(
    route: ClimbingRoute,
    wallImageBitmap: ImageBitmap?,
    spotlightMode: Boolean,
    bgDimFactor: Float,
    profile: ClimberProfile,
    onUpdatePoseFrame: (Int, PoseFrame) -> Unit,
    onAddPoseFrame: (PoseFrame) -> Unit,
    onDeletePoseFrame: (Int) -> Unit,
    onUpdateMannequinScale: (Float) -> Unit,
    onRecalibrate: ((String) -> Unit) -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val jointHitRadiusPx = with(density) { 42.dp.toPx() }
    val scrollState = rememberScrollState()

    val wallAspectRatio = remember(wallImageBitmap) {
        if (wallImageBitmap != null && wallImageBitmap.height > 0) {
            (wallImageBitmap.width.toFloat() / wallImageBitmap.height.toFloat()).coerceIn(0.45f, 1.8f)
        } else 0.75f
    }

    val frames = route.poseFrames.ifEmpty {
        listOf(
            PoseFrame(
                id = "default_pf",
                label = "פריים 1",
                hip = NormPoint(0.50f, 0.70f),
                leftHand = NormPoint(0.40f, 0.56f),
                rightHand = NormPoint(0.60f, 0.56f),
                leftFoot = NormPoint(0.42f, 0.85f),
                rightFoot = NormPoint(0.58f, 0.85f)
            )
        )
    }

    var sliderPos by remember(route.id) { mutableFloatStateOf(0f) }
    var isPlaying by remember(route.id) { mutableStateOf(false) }
    var snapToHolds by remember { mutableStateOf(true) }
    var isCalibrating by remember { mutableStateOf(false) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var activeJoint by remember(route.id) { mutableStateOf<DragJoint?>(null) }

    val maxSlider = (frames.size - 1).coerceAtLeast(0).toFloat()
    LaunchedEffect(frames.size) {
        if (sliderPos > maxSlider) sliderPos = maxSlider
    }

    LaunchedEffect(isPlaying, frames.size) {
        if (!isPlaying || frames.size < 2) return@LaunchedEffect
        while (isPlaying) {
            delay(16L)
            sliderPos += 0.012f
            if (sliderPos >= maxSlider) {
                sliderPos = 0f
            }
        }
    }

    val interpolatedPose = remember(frames, sliderPos) {
        IkSolver.interpolateFrames(frames, sliderPos) ?: frames.first()
    }
    val nearestFrameIdx = round(sliderPos).toInt().coerceIn(0, frames.size - 1)

    val skeleton = remember(
        interpolatedPose,
        profile,
        canvasSize,
        route.estimatedWallHeightM,
        route.mannequinScale
    ) {
        if (canvasSize.width > 0 && canvasSize.height > 0) {
            IkSolver.solveSkeleton(
                pose = interpolatedPose,
                profile = profile,
                canvasWidth = canvasSize.width.toFloat(),
                canvasHeight = canvasSize.height.toFloat(),
                estimatedWallHeightM = route.estimatedWallHeightM,
                mannequinScale = route.mannequinScale
            )
        } else null
    }

    val currentSkeleton by rememberUpdatedState(skeleton)
    val currentFrames by rememberUpdatedState(frames)
    val currentHolds by rememberUpdatedState(route.holds)
    val currentSnap by rememberUpdatedState(snapToHolds)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState, enabled = activeJoint == null)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Telemetry bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val overstretched = (skeleton?.maxExtensionRatio ?: 0f) > 1.03f
            Surface(
                color = if (overstretched) DangerRed.copy(alpha = 0.2f) else AccentGreen.copy(alpha = 0.18f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.weight(1f)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        if (overstretched) Icons.Rounded.Warning else Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = if (overstretched) DangerRed else AccentGreen,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = if (overstretched) "מתיחת יתר (Reach)" else "טווח הגעה תקין",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (overstretched) DangerRed else AccentGreen
                    )
                }
            }

            FilterChip(
                selected = snapToHolds,
                onClick = { snapToHolds = !snapToHolds },
                label = { Text("הצמדה לאחיזות", fontSize = 11.sp) }
            )
        }

        // Interactive mannequin canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(wallAspectRatio)
                .clip(RoundedCornerShape(16.dp))
                .border(1.dp, BorderSubtle, RoundedCornerShape(16.dp))
                .onSizeChanged { canvasSize = it }
                .pointerInput(route.id) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val skel = currentSkeleton ?: return@awaitEachGesture
                        val candidates = listOf(
                            DragJoint.LEFT_HAND to skel.leftArm.end,
                            DragJoint.RIGHT_HAND to skel.rightArm.end,
                            DragJoint.LEFT_FOOT to skel.leftLeg.end,
                            DragJoint.RIGHT_FOOT to skel.rightLeg.end,
                            DragJoint.HIP to skel.hip
                        )
                        val closest = candidates.minByOrNull { (_, pt) ->
                            hypot(pt.x - down.position.x, pt.y - down.position.y)
                        }
                        val joint = if (closest != null &&
                            hypot(closest.second.x - down.position.x, closest.second.y - down.position.y) < jointHitRadiusPx
                        ) closest.first else return@awaitEachGesture

                        isPlaying = false
                        activeJoint = joint
                        try {
                            drag(down.id) { change ->
                                if (canvasSize.width == 0 || canvasSize.height == 0) return@drag
                                change.consume()
                                val idx = round(sliderPos).toInt().coerceIn(0, currentFrames.size - 1)
                                sliderPos = idx.toFloat()
                                val base = currentFrames[idx]

                                fun targetFromPointer(allowSnap: Boolean): NormPoint {
                                    var nx = (change.position.x / canvasSize.width).coerceIn(0.05f, 0.95f)
                                    var ny = (change.position.y / canvasSize.height).coerceIn(0.05f, 0.95f)
                                    if (allowSnap && currentSnap) {
                                        val nearHold = currentHolds.minByOrNull { h ->
                                            hypot(h.x - nx, h.y - ny)
                                        }
                                        if (nearHold != null && hypot(nearHold.x - nx, nearHold.y - ny) < 0.045f) {
                                            nx = nearHold.x
                                            ny = nearHold.y
                                        }
                                    }
                                    return NormPoint(nx, ny)
                                }

                                val updated = when (joint) {
                                    DragJoint.HIP -> base.copy(hip = targetFromPointer(allowSnap = false))
                                    DragJoint.LEFT_HAND -> base.copy(leftHand = targetFromPointer(allowSnap = true))
                                    DragJoint.RIGHT_HAND -> base.copy(rightHand = targetFromPointer(allowSnap = true))
                                    DragJoint.LEFT_FOOT -> base.copy(leftFoot = targetFromPointer(allowSnap = true))
                                    DragJoint.RIGHT_FOOT -> base.copy(rightFoot = targetFromPointer(allowSnap = true))
                                }
                                onUpdatePoseFrame(idx, updated)
                            }
                        } finally {
                            activeJoint = null
                        }
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawWallWithHighlightedHolds(
                    wallBitmap = wallImageBitmap,
                    holds = route.holds,
                    selectedHoldId = null,
                    spotlightMode = spotlightMode,
                    showStepBadges = false,
                    bgDimFactor = bgDimFactor
                )

                skeleton?.let { skel ->
                    // Scale limb stroke widths proportionally to actual climber pixel height
                    val limbUnit = (skel.climberHeightPx * 0.024f).coerceIn(4.5f, 16f)
                    val handleRad = (skel.climberHeightPx * 0.026f).coerceIn(7f, 16f)

                    fun drawLimb(limb: LimbSolution, color: Color) {
                        val limbColor = if (limb.isOverstretched) DangerRed else color
                        drawLine(limbColor, limb.root, limb.mid, strokeWidth = limbUnit * 1.05f, cap = StrokeCap.Round)
                        drawLine(limbColor, limb.mid, limb.end, strokeWidth = limbUnit * 0.90f, cap = StrokeCap.Round)
                        drawCircle(Color.White, radius = (limbUnit * 0.45f).coerceAtLeast(3f), center = limb.mid)
                    }

                    drawLine(Color(0xFFE2E8F0), skel.leftShoulder, skel.rightShoulder, strokeWidth = limbUnit * 1.15f, cap = StrokeCap.Round)
                    drawLine(Color(0xFFE2E8F0), skel.neck, skel.hip, strokeWidth = limbUnit * 1.35f, cap = StrokeCap.Round)
                    drawLine(Color(0xFFE2E8F0), skel.leftHipJoint, skel.rightHipJoint, strokeWidth = limbUnit * 1.05f, cap = StrokeCap.Round)

                    drawLimb(skel.leftArm, AccentCyan)
                    drawLimb(skel.rightArm, AccentCyan)
                    drawLimb(skel.leftLeg, AccentOrange)
                    drawLimb(skel.rightLeg, AccentOrange)

                    drawCircle(Color(0xFFE2E8F0), radius = skel.headRadiusPx, center = skel.head)
                    drawCircle(BgDark, radius = skel.headRadiusPx, center = skel.head, style = Stroke(width = (limbUnit * 0.28f).coerceAtLeast(2f)))

                    // Center of Mass plumb line
                    drawLine(
                        color = if (skel.isBalancedOverFeet) AccentGreen.copy(alpha = 0.55f) else AccentAmber.copy(alpha = 0.65f),
                        start = skel.centerOfMass,
                        end = Offset(skel.centerOfMass.x, size.height * 0.96f),
                        strokeWidth = (limbUnit * 0.28f).coerceAtLeast(2f)
                    )
                    drawCircle(
                        color = if (skel.isBalancedOverFeet) AccentGreen else AccentAmber,
                        radius = (handleRad * 0.72f).coerceAtLeast(5f),
                        center = skel.centerOfMass
                    )
                    drawCircle(
                        color = Color.White,
                        radius = (handleRad * 0.72f).coerceAtLeast(5f),
                        center = skel.centerOfMass,
                        style = Stroke(width = 2f)
                    )

                    val handles = listOf(
                        skel.leftArm.end to AccentCyan,
                        skel.rightArm.end to AccentCyan,
                        skel.leftLeg.end to AccentOrange,
                        skel.rightLeg.end to AccentOrange,
                        skel.hip to Color(0xFFFACC15)
                    )
                    handles.forEach { (pt, col) ->
                        drawCircle(col.copy(alpha = 0.30f), radius = handleRad * 1.85f, center = pt)
                        drawCircle(col, radius = handleRad * 0.92f, center = pt)
                        drawCircle(Color.White, radius = handleRad * 0.92f, center = pt, style = Stroke(width = 2f))
                    }
                }
            }
        }

        // Restored Mannequin Scale & Context Calibration Card
        Card(
            colors = CardDefaults.cardColors(containerColor = SurfaceDark),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, BorderSubtle, RoundedCornerShape(16.dp))
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "התאמת גודל דמות לקיר (${String.format(Locale.US, "%.2f", route.mannequinScale)}x)",
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary,
                            fontSize = 13.sp
                        )
                        Text(
                            route.wallScaleHint.ifBlank {
                                "גובה תמונה משוער: ~${String.format(Locale.US, "%.1f", route.estimatedWallHeightM)} מ׳ • גובה מטפס: ${profile.heightCm} ס״מ"
                            },
                            fontSize = 11.sp,
                            color = AccentCyan
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            isCalibrating = true
                            onRecalibrate { hint ->
                                isCalibrating = false
                                Toast.makeText(context, "כויל אוטומטית: $hint", Toast.LENGTH_SHORT).show()
                            }
                        },
                        enabled = !isCalibrating,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Icon(Icons.Rounded.Straighten, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (isCalibrating) "מכייל..." else "כייל לקיר", fontSize = 11.sp)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalIconButton(
                        onClick = { onUpdateMannequinScale((route.mannequinScale - 0.1f).coerceAtLeast(0.4f)) },
                        modifier = Modifier.size(30.dp)
                    ) { Text("-", fontWeight = FontWeight.Bold) }

                    Slider(
                        value = route.mannequinScale.coerceIn(0.4f, 2.2f),
                        onValueChange = { onUpdateMannequinScale(it) },
                        valueRange = 0.4f..2.2f,
                        modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(thumbColor = AccentCyan, activeTrackColor = AccentCyan)
                    )

                    FilledTonalIconButton(
                        onClick = { onUpdateMannequinScale((route.mannequinScale + 0.1f).coerceAtMost(2.2f)) },
                        modifier = Modifier.size(30.dp)
                    ) { Text("+", fontWeight = FontWeight.Bold) }
                }
            }
        }

        // Continuous Pose Frame Slider Card
        Card(
            colors = CardDefaults.cardColors(containerColor = SurfaceDark),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, BorderSubtle, RoundedCornerShape(16.dp))
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "פריים ${nearestFrameIdx + 1}/${frames.size}: ${interpolatedPose.label}",
                        fontWeight = FontWeight.Bold,
                        color = TextPrimary,
                        fontSize = 14.sp
                    )
                    Text(
                        "גובה ${profile.heightCm} ס״מ",
                        fontSize = 12.sp,
                        color = TextSecondary
                    )
                }

                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Slider(
                        value = sliderPos.coerceIn(0f, maxSlider.coerceAtLeast(0.001f)),
                        onValueChange = {
                            isPlaying = false
                            sliderPos = it
                        },
                        valueRange = 0f..maxSlider.coerceAtLeast(0.001f),
                        enabled = frames.size > 1,
                        colors = SliderDefaults.colors(
                            thumbColor = AccentOrange,
                            activeTrackColor = AccentOrange
                        )
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        frames.forEachIndexed { idx, _ ->
                            val active = idx == nearestFrameIdx
                            Box(
                                modifier = Modifier
                                    .size(if (active) 12.dp else 8.dp)
                                    .clip(CircleShape)
                                    .background(if (active) AccentOrange else TextSecondary.copy(alpha = 0.4f))
                                    .clickable {
                                        isPlaying = false
                                        sliderPos = idx.toFloat()
                                    }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            FilledTonalIconButton(
                                onClick = {
                                    isPlaying = false
                                    sliderPos = (nearestFrameIdx - 1).coerceAtLeast(0).toFloat()
                                }
                            ) { Icon(Icons.Rounded.SkipPrevious, contentDescription = "פריים קודם") }

                            Button(
                                onClick = { isPlaying = !isPlaying },
                                enabled = frames.size > 1,
                                colors = ButtonDefaults.buttonColors(containerColor = AccentOrange),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                            ) {
                                Icon(
                                    if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    tint = Color(0xFF1A0D06)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    if (isPlaying) "עצור" else "הרץ",
                                    color = Color(0xFF1A0D06),
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            FilledTonalIconButton(
                                onClick = {
                                    isPlaying = false
                                    sliderPos = (nearestFrameIdx + 1).coerceAtMost(frames.size - 1).toFloat()
                                }
                            ) { Icon(Icons.Rounded.SkipNext, contentDescription = "פריים הבא") }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            OutlinedButton(
                                onClick = {
                                    isPlaying = false
                                    val nextIndex = route.poseFrames.size
                                    onAddPoseFrame(interpolatedPose)
                                    sliderPos = nextIndex.toFloat()
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(2.dp))
                                Text("פריים", fontSize = 12.sp)
                            }
                            if (frames.size > 1) {
                                IconButton(
                                    onClick = {
                                        isPlaying = false
                                        onDeletePoseFrame(nearestFrameIdx)
                                    }
                                ) {
                                    Icon(Icons.Rounded.Delete, contentDescription = "מחק פריים", tint = DangerRed)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// =====================================================================
// SUB-TAB 3: MEDIA3 SLOW-MOTION VIDEO & FRAME EXTRACTION
// =====================================================================
@Composable
private fun VideoAnalysisTab(
    route: ClimbingRoute,
    onAttachVideo: (Uri) -> Unit,
    onExtractFrame: (videoUri: String, posMs: Long, onResult: (Boolean) -> Unit) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var isExtracting by remember { mutableStateOf(false) }

    val videoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) onAttachVideo(uri) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (route.videoUri == null) {
            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, BorderSubtle, RoundedCornerShape(16.dp))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        Icons.Rounded.Videocam,
                        contentDescription = null,
                        tint = AccentCyan,
                        modifier = Modifier.size(48.dp)
                    )
                    Text(
                        "אין סרטון מצורף למסלול זה",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = TextPrimary
                    )
                    Text(
                        "בחר סרטון טיפוס מהמכשיר כדי לנגן בהילוך איטי, לנתח צעדים ולחלץ פריים לזיהוי מסלול אוטומטי.",
                        fontSize = 13.sp,
                        color = TextSecondary
                    )
                    Button(
                        onClick = { videoPicker.launch(arrayOf("video/*")) },
                        colors = ButtonDefaults.buttonColors(containerColor = AccentOrange)
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = Color(0xFF1A0D06))
                        Spacer(Modifier.width(6.dp))
                        Text("צרף סרטון מהגלריה", color = Color(0xFF1A0D06), fontWeight = FontWeight.Bold)
                    }
                }
            }
        } else {
            val videoUriStr = route.videoUri
            val exoPlayer = remember(videoUriStr) {
                ExoPlayer.Builder(context).build().apply {
                    setMediaItem(MediaItem.fromUri(Uri.parse(videoUriStr)))
                    prepare()
                    playWhenReady = false
                }
            }

            DisposableEffect(lifecycleOwner, exoPlayer) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_PAUSE) {
                        exoPlayer.pause()
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                    exoPlayer.release()
                }
            }

            LaunchedEffect(playbackSpeed, exoPlayer) {
                exoPlayer.setPlaybackSpeed(playbackSpeed)
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.75f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black)
                    .border(1.dp, BorderSubtle, RoundedCornerShape(16.dp))
            ) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = exoPlayer
                            useController = true
                        }
                    },
                    update = { it.player = exoPlayer },
                    modifier = Modifier.fillMaxSize()
                )
            }

            Text("מהירות ניגון (הילוך איטי):", fontSize = 13.sp, color = TextSecondary)
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(0.25f, 0.5f, 0.75f, 1.0f).forEach { speed ->
                        FilterChip(
                            selected = playbackSpeed == speed,
                            onClick = { playbackSpeed = speed },
                            label = { Text("${speed}x", maxLines = 1, fontSize = 12.sp) }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            exoPlayer.pause()
                            exoPlayer.seekTo((exoPlayer.currentPosition - 100L).coerceAtLeast(0L))
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.FastRewind, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("-0.1 שנ׳", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            exoPlayer.pause()
                            exoPlayer.seekTo(exoPlayer.currentPosition + 100L)
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("+0.1 שנ׳", fontSize = 12.sp)
                        Spacer(Modifier.width(4.dp))
                        Icon(Icons.Rounded.FastForward, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                }
            }

            Button(
                onClick = {
                    exoPlayer.pause()
                    isExtracting = true
                    onExtractFrame(videoUriStr, exoPlayer.currentPosition) { ok ->
                        isExtracting = false
                        Toast.makeText(
                            context,
                            if (ok) "הפריים חולץ — מזהה מסלולים..." else "לא ניתן לחלץ פריים מהסרטון",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                enabled = !isExtracting,
                colors = ButtonDefaults.buttonColors(containerColor = AccentOrange),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.PhotoCamera, contentDescription = null, tint = Color(0xFF1A0D06))
                Spacer(Modifier.width(8.dp))
                Text(
                    if (isExtracting) "מחלץ פריים..." else "חלץ פריים נוכחי וזהה מסלולים",
                    color = Color(0xFF1A0D06),
                    fontWeight = FontWeight.Bold
                )
            }

            TextButton(
                onClick = { videoPicker.launch(arrayOf("video/*")) },
                modifier = Modifier.align(Alignment.CenterHorizontally)
            ) {
                Text("החלף סרטון")
            }
        }
    }
}
