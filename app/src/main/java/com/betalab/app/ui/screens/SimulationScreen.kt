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
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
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
import com.betalab.app.model.*
import com.betalab.app.ui.components.ImageCropDialog
import com.betalab.app.ui.components.drawSelectableWallOverlay
import com.betalab.app.ui.components.drawWallWithHighlightedHolds
import com.betalab.app.ui.components.isPointInContour
import com.betalab.app.ui.components.isPointInSpotlightHold
import com.betalab.app.ui.components.roleBorderColor
import com.betalab.app.ui.components.parseHoldColor
import com.betalab.app.ui.theme.*
import com.betalab.app.viewmodel.DetectionUiState
import com.betalab.app.viewmodel.InlineSelectionMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

@Composable
fun SimulationScreen(
    route: ClimbingRoute?,
    detectionState: DetectionUiState,
    loadWallBitmap: (String) -> Bitmap?,
    loadPreviewBitmap: (Uri) -> Bitmap?,
    onAddHoldSmart: (routeId: String, x: Float, y: Float, role: HoldRole, featureMode: Boolean, onResult: (Hold?) -> Unit) -> Unit,
    onAddRingHold: (routeId: String, x: Float, y: Float, radius: Float, role: HoldRole, isFeature: Boolean) -> Hold,
    onAddPolygonFeature: (routeId: String, List<NormPoint>, HoldRole, Boolean) -> Hold?,
    onSaveRouteAsWall: (routeId: String, wallName: String, onDone: (Int) -> Unit) -> Unit,
    onUpdateHold: (routeId: String, Hold) -> Unit,
    onDeleteHold: (routeId: String, holdId: String) -> Unit,
    onDeleteHolds: (routeId: String, Set<String>) -> Unit,
    onAttachImage: (routeId: String, Uri, ImageEditParams) -> Unit,
    onCropExistingImage: (routeId: String, ImageEditParams, Boolean) -> Unit,
    onAttachVideo: (routeId: String, Uri) -> Unit,
    onScanRoutes: (routeId: String, imageUri: String) -> Unit,
    onScanWallFeatures: (routeId: String, imageUri: String) -> Unit,
    onScanFlashAllHolds: (routeId: String, imageUri: String) -> Unit,
    onDetectPointDuringSelection: (imageUri: String, x: Float, y: Float, featureMode: Boolean, onResult: (Hold?) -> Unit) -> Unit,
    onApplyDetectedCandidate: (routeId: String, DetectedRouteCandidate, List<Hold>) -> Unit,
    onApplySelectedFeatures: (routeId: String, List<Hold>) -> Unit,
    onApplyFlashSelectedHolds: (routeId: String, List<Hold>) -> Unit,
    onDismissSelectionMode: () -> Unit,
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
    var bgDimFactor by remember(route.id) { mutableFloatStateOf(0.38f) }
    var roleColorBorders by remember(route.id) { mutableStateOf(true) }
    val subTabs = listOf("תמונה ואחיזות", "וידאו ופריימים")

    // Switch back to image tab automatically when entering a scan/selection mode
    LaunchedEffect(detectionState.selectionMode, detectionState.isScanning) {
        if (detectionState.routeId == route.id &&
            (detectionState.isScanning || detectionState.selectionMode != InlineSelectionMode.NONE)
        ) {
            activeSubTab = 0
        }
    }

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
                detectionState = if (detectionState.routeId == route.id) detectionState else DetectionUiState(),
                spotlightMode = spotlightMode,
                roleColorBorders = roleColorBorders,
                bgDimFactor = bgDimFactor,
                onToggleSpotlight = { spotlightMode = !spotlightMode },
                onToggleRoleBorders = { roleColorBorders = !roleColorBorders },
                onChangeDimFactor = { bgDimFactor = it },
                onAddHoldSmart = { x, y, role, featMode, cb -> onAddHoldSmart(route.id, x, y, role, featMode, cb) },
                onAddRingHold = { x, y, rad, role, isFeat -> onAddRingHold(route.id, x, y, rad, role, isFeat) },
                onAddPolygonFeature = { pts, role, isFeat -> onAddPolygonFeature(route.id, pts, role, isFeat) },
                onSaveRouteAsWall = { wName, cb -> onSaveRouteAsWall(route.id, wName, cb) },
                onUpdateHold = { onUpdateHold(route.id, it) },
                loadPreviewBitmap = loadPreviewBitmap,
                onDeleteHold = { onDeleteHold(route.id, it) },
                onDeleteHolds = { onDeleteHolds(route.id, it) },
                onAttachImage = { uri, edit -> onAttachImage(route.id, uri, edit) },
                onCropExistingImage = { edit, rescan -> onCropExistingImage(route.id, edit, rescan) },
                onScanRoutes = { uri -> onScanRoutes(route.id, uri) },
                onScanFeatures = { uri -> onScanWallFeatures(route.id, uri) },
                onScanFlashAll = { uri -> onScanFlashAllHolds(route.id, uri) },
                onDetectPointDuringSelection = { x, y, featMode, cb ->
                    val uri = route.imageUri
                    if (uri != null) {
                        onDetectPointDuringSelection(uri, x, y, featMode, cb)
                    } else cb(null)
                },
                onApplyDetectedCandidate = { cand, extraFeats ->
                    spotlightMode = true
                    onApplyDetectedCandidate(route.id, cand, extraFeats)
                },
                onApplySelectedFeatures = { feats ->
                    spotlightMode = true
                    onApplySelectedFeatures(route.id, feats)
                },
                onApplyFlashSelectedHolds = { holds ->
                    spotlightMode = true
                    onApplyFlashSelectedHolds(route.id, holds)
                },
                onDismissSelectionMode = onDismissSelectionMode
            )
            1 -> VideoAnalysisTab(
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
}

// =====================================================================
// SUB-TAB 1: FULL-CANVAS HOLDS, INLINE SELECTION MODES & PINCH/BUTTON ZOOM
// =====================================================================
private enum class EditAddTool(val labelHe: String) {
    RING("טבעת שקופה"),
    POLYGON("פוליגון פיצ׳ר"),
    WAND("מטה קסם")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HoldsEditorTab(
    route: ClimbingRoute,
    wallImageBitmap: ImageBitmap?,
    detectionState: DetectionUiState,
    spotlightMode: Boolean,
    roleColorBorders: Boolean,
    bgDimFactor: Float,
    onToggleSpotlight: () -> Unit,
    onToggleRoleBorders: () -> Unit,
    onChangeDimFactor: (Float) -> Unit,
    onAddHoldSmart: (Float, Float, HoldRole, Boolean, (Hold?) -> Unit) -> Unit,
    onAddRingHold: (Float, Float, Float, HoldRole, Boolean) -> Hold,
    onAddPolygonFeature: (List<NormPoint>, HoldRole, Boolean) -> Hold?,
    onSaveRouteAsWall: (String, (Int) -> Unit) -> Unit,
    onUpdateHold: (Hold) -> Unit,
    loadPreviewBitmap: (Uri) -> Bitmap?,
    onDeleteHold: (String) -> Unit,
    onDeleteHolds: (Set<String>) -> Unit,
    onAttachImage: (Uri, ImageEditParams) -> Unit,
    onCropExistingImage: (ImageEditParams, Boolean) -> Unit,
    onScanRoutes: (String) -> Unit,
    onScanFeatures: (String) -> Unit,
    onScanFlashAll: (String) -> Unit,
    onDetectPointDuringSelection: (Float, Float, Boolean, (Hold?) -> Unit) -> Unit,
    onApplyDetectedCandidate: (DetectedRouteCandidate, List<Hold>) -> Unit,
    onApplySelectedFeatures: (List<Hold>) -> Unit,
    onApplyFlashSelectedHolds: (List<Hold>) -> Unit,
    onDismissSelectionMode: () -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val hitRadiusPx = with(density) { 32.dp.toPx() }

    val selectionMode = detectionState.selectionMode
    val isScanning = detectionState.isScanning

    // Standard View/Edit state
    var isEditMode by remember(route.id) { mutableStateOf(false) }
    var editTool by remember(route.id) { mutableStateOf(EditAddTool.RING) }
    var activeRole by remember(route.id) { mutableStateOf(HoldRole.HAND) }
    var activeIsFeature by remember(route.id) { mutableStateOf(false) }
    var lastRingRadius by remember { mutableFloatStateOf(0.042f) }
    var draftPolygon by remember(route.id) { mutableStateOf(emptyList<NormPoint>()) }
    var isMultiDeleteMode by remember(route.id) { mutableStateOf(false) }
    var markedForDeleteIds by remember(route.id) { mutableStateOf(emptySet<String>()) }
    var selectedHoldId by remember(route.id) { mutableStateOf<String?>(null) }
    var draggingHoldId by remember(route.id) { mutableStateOf<String?>(null) }
    var showSaveWallDialog by remember(route.id) { mutableStateOf(false) }

    // Inline Picker States (reset cleanly when switching selectionMode or route)
    var selectedRouteCandIdx by remember(route.id, detectionState.candidates) { mutableIntStateOf(0) }
    var includeRouteFeatures by remember(route.id, detectionState.candidates) { mutableStateOf(false) }
    var selectedFeatureOrder by remember(route.id, selectionMode) { mutableStateOf(emptyList<String>()) }
    var selectedFlashOrder by remember(route.id, selectionMode) { mutableStateOf(emptyList<String>()) }
    var flashShowFeatures by remember(route.id, selectionMode) { mutableStateOf(true) }

    // Zoom & Pan state on the main canvas (works in ALL modes, especially Flash!)
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var zoomScale by remember(route.id) { mutableFloatStateOf(1f) }
    var panOffset by remember(route.id) { mutableStateOf(Offset.Zero) }

    fun clampPan(offset: Offset, scale: Float, size: IntSize): Offset {
        if (scale <= 1.01f || size.width == 0 || size.height == 0) return Offset.Zero
        val maxX = (size.width * (scale - 1f)) * 0.5f
        val maxY = (size.height * (scale - 1f)) * 0.5f
        return Offset(offset.x.coerceIn(-maxX, maxX), offset.y.coerceIn(-maxY, maxY))
    }

    fun updateZoom(newScale: Float) {
        val clamped = newScale.coerceIn(1f, 4.5f)
        zoomScale = clamped
        panOffset = clampPan(panOffset, clamped, canvasSize)
    }

    LaunchedEffect(selectionMode) {
        if (selectionMode != InlineSelectionMode.NONE) {
            isMultiDeleteMode = false
            markedForDeleteIds = emptySet()
            draftPolygon = emptyList()
        }
        // Preserve zoomScale & panOffset so the user stays zoomed in across modes!
    }

    val scrollState = rememberScrollState()
    val selectedHold = route.holds.firstOrNull { it.id == selectedHoldId }
    val activeRouteCandidate = detectionState.candidates.getOrNull(selectedRouteCandIdx)
    val flashVisibleCandidates = remember(detectionState.allWallHolds, flashShowFeatures) {
        if (flashShowFeatures) detectionState.allWallHolds else detectionState.allWallHolds.filterNot { it.isWallFeature }
    }

    // Fresh references for pointerInput lambdas
    val currentHolds by rememberUpdatedState(route.holds)
    val currentEditMode by rememberUpdatedState(isEditMode)
    val currentEditTool by rememberUpdatedState(editTool)
    val currentActiveRole by rememberUpdatedState(activeRole)
    val currentActiveIsFeature by rememberUpdatedState(activeIsFeature)
    val currentRingRadius by rememberUpdatedState(lastRingRadius)
    val currentDraftPoly by rememberUpdatedState(draftPolygon)
    val currentMultiDelete by rememberUpdatedState(isMultiDeleteMode)
    val currentSelectionMode by rememberUpdatedState(selectionMode)
    val currentFeatures by rememberUpdatedState(detectionState.detectedFeatures)
    val currentFlashCandidates by rememberUpdatedState(flashVisibleCandidates)
    val currentZoom by rememberUpdatedState(zoomScale)
    val currentPan by rememberUpdatedState(panOffset)

    var pendingNewImageUri by remember(route.id) { mutableStateOf<Uri?>(null) }
    var showCropExistingDialog by remember(route.id) { mutableStateOf(false) }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) pendingNewImageUri = uri }

    val wallAspectRatio = remember(wallImageBitmap) {
        if (wallImageBitmap != null && wallImageBitmap.height > 0) {
            (wallImageBitmap.width.toFloat() / wallImageBitmap.height.toFloat()).coerceIn(0.45f, 1.8f)
        } else 0.75f
    }

    // Converts a screen tap inside the Box into normalized 0..1 image coordinates, accounting for zoom & pan
    fun screenTapToNorm(tap: Offset): Pair<Float, Float>? {
        if (canvasSize.width == 0 || canvasSize.height == 0) return null
        val w = canvasSize.width.toFloat()
        val h = canvasSize.height.toFloat()
        val imgX = (tap.x - w * 0.5f - currentPan.x) / currentZoom + w * 0.5f
        val imgY = (tap.y - h * 0.5f - currentPan.y) / currentZoom + h * 0.5f
        return (imgX / w).coerceIn(0f, 1f) to (imgY / h).coerceIn(0f, 1f)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState, enabled = draggingHoldId == null)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // -----------------------------------------------------------------
        // TOP CONTEXTUAL BAR (Normal Mode vs Inline Selection Modes)
        // -----------------------------------------------------------------
        if (isScanning) {
            Card(
                colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, AccentOrange.copy(alpha = 0.6f), RoundedCornerShape(14.dp))
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(color = AccentOrange, modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                    Text(
                        detectionState.scanningMessage.ifBlank { "מזהה אחיזות בתמונה..." },
                        color = TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        } else when (selectionMode) {
            InlineSelectionMode.NONE -> {
                // Standard Photo + Scan bar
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
                            colors = ButtonDefaults.buttonColors(containerColor = AccentOrange),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1.25f)
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = Color(0xFF1A0D06), modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("זהה מסלולים בתמונה", color = Color(0xFF1A0D06), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }
                    }
                }

                // Mode chips (Features, Opt-in Flash, Edit/Magic Wand, Spotlight)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (route.imageUri != null) {
                        AssistChip(
                            onClick = { showCropExistingDialog = true },
                            leadingIcon = {
                                Icon(Icons.Rounded.Crop, contentDescription = null, tint = AccentOrange, modifier = Modifier.size(16.dp))
                            },
                            label = { Text("חתוך תמונה", fontSize = 12.sp) }
                        )
                        AssistChip(
                            onClick = { onScanFeatures(route.imageUri) },
                            leadingIcon = {
                                Icon(Icons.Rounded.ChangeHistory, contentDescription = null, tint = AccentAmber, modifier = Modifier.size(16.dp))
                            },
                            label = { Text("+ פיצ׳רים (ווליומים)", fontSize = 12.sp) }
                        )
                        AssistChip(
                            onClick = { onScanFlashAll(route.imageUri) },
                            leadingIcon = {
                                Icon(Icons.Rounded.FlashOn, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(16.dp))
                            },
                            label = { Text("מצב Flash (כל הקיר)", fontSize = 12.sp) }
                        )
                    }

                    FilterChip(
                        selected = isEditMode,
                        onClick = {
                            isEditMode = !isEditMode
                            draftPolygon = emptyList()
                            if (isEditMode) {
                                isMultiDeleteMode = false
                                markedForDeleteIds = emptySet()
                            }
                        },
                        leadingIcon = {
                            Icon(
                                if (isEditMode) Icons.Rounded.Edit else Icons.Rounded.Visibility,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = { Text(if (isEditMode) "מצב עריכה פעיל" else "מצב צפייה", fontSize = 12.sp) }
                    )

                    if (route.holds.isNotEmpty()) {
                        FilterChip(
                            selected = isMultiDeleteMode,
                            onClick = {
                                isMultiDeleteMode = !isMultiDeleteMode
                                markedForDeleteIds = emptySet()
                                draftPolygon = emptyList()
                                if (isMultiDeleteMode) {
                                    isEditMode = false
                                    selectedHoldId = null
                                }
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Rounded.DeleteSweep,
                                    contentDescription = null,
                                    tint = if (isMultiDeleteMode) DangerRed else TextSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = { Text("מחיקה מרובה", fontSize = 12.sp) }
                        )
                    }

                    if (route.imageUri != null) {
                        FilterChip(
                            selected = spotlightMode,
                            onClick = onToggleSpotlight,
                            leadingIcon = {
                                Icon(Icons.Rounded.Contrast, contentDescription = null, modifier = Modifier.size(16.dp))
                            },
                            label = { Text(if (spotlightMode) "הבלטה (אפור)" else "תמונה רגילה", fontSize = 12.sp) }
                        )

                        FilterChip(
                            selected = roleColorBorders,
                            onClick = onToggleRoleBorders,
                            label = { Text(if (roleColorBorders) "מסגרות Retro Flash" else "צבע פלסטיק", fontSize = 12.sp) }
                        )

                        AssistChip(
                            onClick = { showSaveWallDialog = true },
                            leadingIcon = {
                                Icon(Icons.Rounded.GridView, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(15.dp))
                            },
                            label = { Text("שמור קיר ספריי", fontSize = 12.sp) }
                        )
                    }
                }

                // Retro Flash Edit Toolkit (shown when Edit Mode is ON)
                if (isEditMode) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.5.dp, if (editTool == EditAddTool.POLYGON) AccentAmber else AccentOrange, RoundedCornerShape(14.dp))
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            // Row 1: Add tool selector (Transparent Ring / Sharp Volume Polygon / Magic Wand)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                EditAddTool.entries.forEach { tool ->
                                    val sel = editTool == tool
                                    FilterChip(
                                        selected = sel,
                                        onClick = {
                                            editTool = tool
                                            draftPolygon = emptyList()
                                            if (tool == EditAddTool.POLYGON) {
                                                activeIsFeature = true
                                            }
                                        },
                                        leadingIcon = {
                                            Icon(
                                                when (tool) {
                                                    EditAddTool.RING -> Icons.Rounded.RadioButtonUnchecked
                                                    EditAddTool.POLYGON -> Icons.Rounded.ChangeHistory
                                                    EditAddTool.WAND -> Icons.Rounded.AutoFixHigh
                                                },
                                                contentDescription = null,
                                                modifier = Modifier.size(15.dp)
                                            )
                                        },
                                        label = {
                                            Text(
                                                tool.labelHe,
                                                fontSize = 12.sp,
                                                fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal
                                            )
                                        }
                                    )
                                }
                            }

                            // Row 2: Quick Retro Flash Role Selector (Start / Hand / Foot / Finish / Feature)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                HoldRole.entries.forEach { role ->
                                    val sel = !activeIsFeature && activeRole == role
                                    val dotColor = roleBorderColor(role, false)
                                    FilterChip(
                                        selected = sel,
                                        onClick = {
                                            activeIsFeature = false
                                            activeRole = role
                                        },
                                        leadingIcon = {
                                            Box(
                                                modifier = Modifier
                                                    .size(10.dp)
                                                    .clip(CircleShape)
                                                    .background(dotColor)
                                            )
                                        },
                                        label = { Text(role.labelHe, fontSize = 11.sp) }
                                    )
                                }
                                FilterChip(
                                    selected = activeIsFeature,
                                    onClick = { activeIsFeature = !activeIsFeature },
                                    leadingIcon = {
                                        Box(
                                            modifier = Modifier
                                                .size(10.dp)
                                                .clip(CircleShape)
                                                .background(roleBorderColor(HoldRole.HAND, true))
                                        )
                                    },
                                    label = { Text("פיצ׳ר", fontSize = 11.sp) }
                                )
                            }

                            // Row 3: Contextual controls for Ring radius OR Polygon vertex drafting
                            when (editTool) {
                                EditAddTool.RING -> {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text("גודל טבעת:", fontSize = 11.sp, color = TextSecondary)
                                        Slider(
                                            value = lastRingRadius,
                                            onValueChange = { lastRingRadius = it },
                                            valueRange = 0.018f..0.13f,
                                            modifier = Modifier.weight(1f),
                                            colors = SliderDefaults.colors(thumbColor = AccentOrange, activeTrackColor = AccentOrange)
                                        )
                                        Text("${(lastRingRadius * 100).toInt()}%", fontSize = 11.sp, color = AccentOrange, fontWeight = FontWeight.Bold)
                                    }
                                }
                                EditAddTool.POLYGON -> {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            if (draftPolygon.isEmpty()) "הקש 3+ קודקודים סביב הפיצ׳ר" else "${draftPolygon.size} קודקודים סומנו",
                                            fontSize = 12.sp,
                                            color = AccentAmber,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            if (draftPolygon.isNotEmpty()) {
                                                TextButton(
                                                    onClick = { draftPolygon = draftPolygon.dropLast(1) },
                                                    contentPadding = PaddingValues(horizontal = 6.dp)
                                                ) { Text("בטל נקודה", fontSize = 11.sp) }
                                            }
                                            Button(
                                                onClick = {
                                                    val created = onAddPolygonFeature(draftPolygon, activeRole, activeIsFeature)
                                                    if (created != null) {
                                                        selectedHoldId = created.id
                                                        draftPolygon = emptyList()
                                                    }
                                                },
                                                enabled = draftPolygon.size >= 3,
                                                colors = ButtonDefaults.buttonColors(containerColor = AccentAmber),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                            ) {
                                                Text("סגור פוליגון", color = Color(0xFF1A0D06), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                            }
                                        }
                                    }
                                }
                                EditAddTool.WAND -> {
                                    Text(
                                        "הקש במרכז אחיזה כדי לזהות אוטומטית את הצורה האמיתית שלה (או עבור לטבעת שקופה לאחיזות קטנות).",
                                        fontSize = 11.sp,
                                        color = TextSecondary
                                    )
                                }
                            }
                        }
                    }
                }

                // Inline Multi-Select Batch Delete Menu (when active)
                if (isMultiDeleteMode) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.5.dp, DangerRed, RoundedCornerShape(14.dp))
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Rounded.DeleteSweep, contentDescription = null, tint = DangerRed, modifier = Modifier.size(18.dp))
                                    Text(
                                        "מחיקה מרובה (${markedForDeleteIds.size} נבחרו)",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        color = TextPrimary
                                    )
                                }
                                TextButton(
                                    onClick = {
                                        isMultiDeleteMode = false
                                        markedForDeleteIds = emptySet()
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) { Text("סיום", fontSize = 12.sp) }
                            }

                            Text(
                                "הקש על אחיזות בתמונה או על המספרים למטה לסימון למחיקה (המספור יתעדכן אוטומטית):",
                                color = TextSecondary,
                                fontSize = 12.sp
                            )

                            // Quick numbered chip menu for selecting overlapping/tiny holds easily
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                route.holds.sortedBy { it.stepOrder }.forEach { hold ->
                                    val marked = hold.id in markedForDeleteIds
                                    FilterChip(
                                        selected = marked,
                                        onClick = {
                                            markedForDeleteIds = if (marked) {
                                                markedForDeleteIds - hold.id
                                            } else {
                                                markedForDeleteIds + hold.id
                                            }
                                        },
                                        colors = FilterChipDefaults.filterChipColors(
                                            selectedContainerColor = DangerRed.copy(alpha = 0.28f),
                                            selectedLabelColor = Color.White
                                        ),
                                        label = {
                                            Text(
                                                text = if (hold.isWallFeature) "#${hold.stepOrder} פיצ׳ר" else "#${hold.stepOrder}",
                                                fontSize = 12.sp,
                                                fontWeight = if (marked) FontWeight.Bold else FontWeight.Normal
                                            )
                                        }
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(
                                    onClick = {
                                        markedForDeleteIds = if (markedForDeleteIds.size == route.holds.size) {
                                            emptySet()
                                        } else {
                                            route.holds.map { it.id }.toSet()
                                        }
                                    }
                                ) {
                                    Text(
                                        if (markedForDeleteIds.size == route.holds.size) "נקה הכל" else "בחר הכל",
                                        fontSize = 12.sp
                                    )
                                }

                                Button(
                                    onClick = {
                                        val count = markedForDeleteIds.size
                                        onDeleteHolds(markedForDeleteIds)
                                        markedForDeleteIds = emptySet()
                                        isMultiDeleteMode = false
                                        selectedHoldId = null
                                        Toast.makeText(
                                            context,
                                            "נמחקו $count אחיזות והמספור עודכן",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    },
                                    enabled = markedForDeleteIds.isNotEmpty(),
                                    colors = ButtonDefaults.buttonColors(containerColor = DangerRed),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                                ) {
                                    Icon(Icons.Rounded.Delete, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        "מחק (${markedForDeleteIds.size})",
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }

            InlineSelectionMode.PICK_ROUTE -> {
                // INLINE Route Selection Panel right above the full-size canvas!
                Card(
                    colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.5.dp, AccentOrange, RoundedCornerShape(14.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = AccentOrange, modifier = Modifier.size(18.dp))
                                Text(
                                    if (detectionState.candidates.isNotEmpty()) {
                                        "זוהו ${detectionState.candidates.size} מסלולים — בחר מסלול:"
                                    } else {
                                        "לא זוהו מסלולים צבעוניים"
                                    },
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    color = TextPrimary
                                )
                            }
                            TextButton(
                                onClick = onDismissSelectionMode,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) { Text("ביטול", fontSize = 12.sp) }
                        }

                        if (detectionState.candidates.isEmpty()) {
                            Text(
                                detectionState.errorMessage ?: "נסה מצב Flash לבחירה חופשית של אחיזות.",
                                color = TextSecondary,
                                fontSize = 12.sp
                            )
                            Button(
                                onClick = { route.imageUri?.let(onScanFlashAll) },
                                colors = ButtonDefaults.buttonColors(containerColor = AccentCyan),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.FlashOn, contentDescription = null, tint = Color(0xFF041A24), modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("עבור למצב Flash (כל האחיזות בקיר)", color = Color(0xFF041A24), fontWeight = FontWeight.Bold)
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                detectionState.candidates.forEachIndexed { idx, cand ->
                                    val isSel = idx == selectedRouteCandIdx
                                    FilterChip(
                                        selected = isSel,
                                        onClick = { selectedRouteCandIdx = idx },
                                        leadingIcon = {
                                            Box(
                                                modifier = Modifier
                                                    .size(13.dp)
                                                    .clip(CircleShape)
                                                    .background(parseHoldColor(cand.colorHex))
                                                    .border(1.dp, Color.White.copy(alpha = 0.7f), CircleShape)
                                            )
                                        },
                                        label = {
                                            Text(
                                                "${cand.colorNameHe} (${cand.holds.size})",
                                                fontSize = 12.sp,
                                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal
                                            )
                                        }
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (detectionState.detectedFeatures.isNotEmpty()) {
                                    FilterChip(
                                        selected = includeRouteFeatures,
                                        onClick = { includeRouteFeatures = !includeRouteFeatures },
                                        label = { Text("+ ${detectionState.detectedFeatures.size} פיצ׳רים", fontSize = 11.sp) }
                                    )
                                }
                                TextButton(
                                    onClick = { route.imageUri?.let(onScanFlashAll) },
                                    contentPadding = PaddingValues(horizontal = 6.dp)
                                ) {
                                    Icon(Icons.Rounded.FlashOn, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(2.dp))
                                    Text("Flash", fontSize = 12.sp)
                                }
                                Spacer(Modifier.weight(1f))
                                if (activeRouteCandidate != null) {
                                    Button(
                                        onClick = {
                                            onApplyDetectedCandidate(
                                                activeRouteCandidate,
                                                if (includeRouteFeatures) detectionState.detectedFeatures else emptyList()
                                            )
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = AccentOrange),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                                    ) {
                                        Text(
                                            "אשר מסלול",
                                            color = Color(0xFF1A0D06),
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            InlineSelectionMode.PICK_FEATURES -> {
                // INLINE Wall Features Selection Panel right above the full-size canvas!
                Card(
                    colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.5.dp, AccentAmber, RoundedCornerShape(14.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Rounded.ChangeHistory, contentDescription = null, tint = AccentAmber, modifier = Modifier.size(18.dp))
                                Text("בחירת פיצ׳רים (${selectedFeatureOrder.size} נבחרו)", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = TextPrimary)
                            }
                            TextButton(
                                onClick = onDismissSelectionMode,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) { Text("ביטול", fontSize = 12.sp) }
                        }

                        Text(
                            "הקש על פיצ׳ר מקווקו בתמונה כדי לבחור/לבטל, או הקש במרכז פיצ׳ר שלא זוהה כדי לחלץ אותו:",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (detectionState.detectedFeatures.isNotEmpty()) {
                                TextButton(
                                    onClick = {
                                        selectedFeatureOrder = if (selectedFeatureOrder.size == detectionState.detectedFeatures.size) {
                                            emptyList()
                                        } else {
                                            detectionState.detectedFeatures.map { it.id }
                                        }
                                    }
                                ) {
                                    Text(
                                        if (selectedFeatureOrder.size == detectionState.detectedFeatures.size) "נקה הכל" else "בחר הכל",
                                        fontSize = 12.sp
                                    )
                                }
                            } else {
                                Spacer(Modifier.width(1.dp))
                            }

                            Button(
                                onClick = {
                                    val map = detectionState.detectedFeatures.associateBy { it.id }
                                    onApplySelectedFeatures(selectedFeatureOrder.mapNotNull { map[it] })
                                },
                                enabled = selectedFeatureOrder.isNotEmpty(),
                                colors = ButtonDefaults.buttonColors(containerColor = AccentAmber),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    "הוסף (${selectedFeatureOrder.size}) למסלול",
                                    color = Color(0xFF1A0D06),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            }

            InlineSelectionMode.PICK_FLASH -> {
                // INLINE Flash All-Holds Selection Panel right above the full-size zoomable canvas!
                Card(
                    colors = CardDefaults.cardColors(containerColor = SurfaceDark),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.5.dp, AccentCyan, RoundedCornerShape(14.dp))
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(Icons.Rounded.FlashOn, contentDescription = null, tint = AccentCyan, modifier = Modifier.size(18.dp))
                                Text(
                                    "מצב Flash — בחירת אחיזות (${selectedFlashOrder.size})",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                    color = TextPrimary
                                )
                            }
                            TextButton(
                                onClick = onDismissSelectionMode,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) { Text("ביטול", fontSize = 12.sp) }
                        }

                        Text(
                            "זוהו ${flashVisibleCandidates.size} אחיזות. עשה זום אין והקש על אחיזות המסלול שלך לפי הסדר (לחיצה ארוכה לזיהוי אחיזה שהתפספסה):",
                            color = TextSecondary,
                            fontSize = 12.sp
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilterChip(
                                selected = flashShowFeatures,
                                onClick = { flashShowFeatures = !flashShowFeatures },
                                label = { Text("פיצ׳רים", fontSize = 11.sp) }
                            )
                            if (selectedFlashOrder.isNotEmpty()) {
                                TextButton(
                                    onClick = { selectedFlashOrder = emptyList() },
                                    contentPadding = PaddingValues(horizontal = 6.dp)
                                ) { Text("נקה", color = DangerRed, fontSize = 12.sp) }
                            }
                            Spacer(Modifier.weight(1f))
                            Button(
                                onClick = {
                                    val map = detectionState.allWallHolds.associateBy { it.id }
                                    onApplyFlashSelectedHolds(selectedFlashOrder.mapNotNull { map[it] })
                                },
                                enabled = selectedFlashOrder.isNotEmpty(),
                                colors = ButtonDefaults.buttonColors(containerColor = AccentOrange),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                Text(
                                    "שמור (${selectedFlashOrder.size})",
                                    color = Color(0xFF1A0D06),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp
                                )
                            }
                        }
                    }
                }
            }
        }

        // -----------------------------------------------------------------
        // FULL-SIZE INTERACTIVE ZOOMABLE WALL CANVAS
        // -----------------------------------------------------------------
        val borderColor = when {
            selectionMode == InlineSelectionMode.PICK_FLASH -> AccentCyan
            selectionMode == InlineSelectionMode.PICK_FEATURES -> AccentAmber
            selectionMode == InlineSelectionMode.PICK_ROUTE -> AccentOrange
            isMultiDeleteMode -> DangerRed
            isEditMode && editTool == EditAddTool.POLYGON -> AccentAmber
            isEditMode -> AccentOrange
            else -> BorderSubtle
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(wallAspectRatio)
                .clip(RoundedCornerShape(16.dp))
                .border(
                    width = if (selectionMode != InlineSelectionMode.NONE || isEditMode || isMultiDeleteMode) 2.dp else 1.dp,
                    color = borderColor,
                    shape = RoundedCornerShape(16.dp)
                )
                .onSizeChanged { canvasSize = it }
                // 1. Tap & Long-Press handler (handles View, Edit, Pick Features, Pick Flash with zoom inversion!)
                .pointerInput(route.id, selectionMode) {
                    detectTapGestures(
                        onTap = { tap ->
                            val (nx, ny) = screenTapToNorm(tap) ?: return@detectTapGestures
                            val effHitRadius = hitRadiusPx / currentZoom

                            when (currentSelectionMode) {
                                InlineSelectionMode.PICK_FLASH -> {
                                    val contourHits = currentFlashCandidates.filter { h ->
                                        isPointInSpotlightHold(nx, ny, h, canvasSize.width.toFloat(), canvasSize.height.toFloat())
                                    }
                                    val hit = contourHits.firstOrNull { !it.isWallFeature }
                                        ?: contourHits.firstOrNull()
                                        ?: currentFlashCandidates.minByOrNull { h ->
                                            hypot((h.x - nx) * canvasSize.width, (h.y - ny) * canvasSize.height)
                                        }?.takeIf { h ->
                                            hypot((h.x - nx) * canvasSize.width, (h.y - ny) * canvasSize.height) < effHitRadius
                                        }
                                    if (hit != null) {
                                        selectedFlashOrder = if (hit.id in selectedFlashOrder) {
                                            selectedFlashOrder - hit.id
                                        } else {
                                            selectedFlashOrder + hit.id
                                        }
                                    }
                                }

                                InlineSelectionMode.PICK_FEATURES -> {
                                    val hit = currentFeatures.firstOrNull { f ->
                                        f.contour.size >= 3 && isPointInContour(nx, ny, f.contour)
                                    } ?: currentFeatures.minByOrNull { f ->
                                        hypot((f.x - nx) * canvasSize.width, (f.y - ny) * canvasSize.height)
                                    }?.takeIf { f ->
                                        hypot((f.x - nx) * canvasSize.width, (f.y - ny) * canvasSize.height) < effHitRadius * 1.25f
                                    }
                                    if (hit != null) {
                                        selectedFeatureOrder = if (hit.id in selectedFeatureOrder) {
                                            selectedFeatureOrder - hit.id
                                        } else {
                                            selectedFeatureOrder + hit.id
                                        }
                                    } else {
                                        onDetectPointDuringSelection(nx, ny, true) { added ->
                                            if (added != null) {
                                                selectedFeatureOrder = selectedFeatureOrder + added.id
                                            } else {
                                                Toast.makeText(
                                                    context,
                                                    "לא זוהה פיצ׳ר ברור כאן — לחץ במרכז הווליום",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                    }
                                }

                                InlineSelectionMode.PICK_ROUTE -> Unit

                                InlineSelectionMode.NONE -> {
                                    // Polygon drafting takes priority while user is tapping volume corners
                                    if (currentEditMode && currentEditTool == EditAddTool.POLYGON) {
                                        val firstPt = currentDraftPoly.firstOrNull()
                                        val closeDistPx = if (firstPt != null) {
                                            hypot((firstPt.x - nx) * canvasSize.width, (firstPt.y - ny) * canvasSize.height)
                                        } else Float.MAX_VALUE

                                        if (currentDraftPoly.size >= 3 && closeDistPx < effHitRadius * 1.1f) {
                                            val created = onAddPolygonFeature(currentDraftPoly, currentActiveRole, currentActiveIsFeature)
                                            if (created != null) selectedHoldId = created.id
                                            draftPolygon = emptyList()
                                        } else {
                                            draftPolygon = currentDraftPoly + NormPoint(nx, ny)
                                        }
                                        return@detectTapGestures
                                    }

                                    val spotHits = currentHolds.filter { h ->
                                        isPointInSpotlightHold(nx, ny, h, canvasSize.width.toFloat(), canvasSize.height.toFloat())
                                    }
                                    val spotHit = spotHits.firstOrNull { !it.isWallFeature } ?: spotHits.firstOrNull()
                                    val hit = spotHit ?: currentHolds.minByOrNull { h ->
                                        hypot((h.x - nx) * canvasSize.width, (h.y - ny) * canvasSize.height)
                                    }?.takeIf { h ->
                                        hypot((h.x - nx) * canvasSize.width, (h.y - ny) * canvasSize.height) < effHitRadius
                                    }

                                    if (currentMultiDelete) {
                                        if (hit != null) {
                                            markedForDeleteIds = if (hit.id in markedForDeleteIds) {
                                                markedForDeleteIds - hit.id
                                            } else {
                                                markedForDeleteIds + hit.id
                                            }
                                        }
                                    } else if (hit != null) {
                                        selectedHoldId = hit.id
                                    } else if (currentEditMode) {
                                        when (currentEditTool) {
                                            EditAddTool.RING -> {
                                                val created = onAddRingHold(
                                                    nx, ny,
                                                    currentRingRadius,
                                                    currentActiveRole,
                                                    currentActiveIsFeature
                                                )
                                                selectedHoldId = created.id
                                            }
                                            EditAddTool.WAND -> {
                                                onAddHoldSmart(nx, ny, currentActiveRole, currentActiveIsFeature) { created ->
                                                    if (created != null) {
                                                        selectedHoldId = created.id
                                                    } else {
                                                        Toast.makeText(
                                                            context,
                                                            "לא זוהתה אחיזה ברורה כאן — נסה כלי 'טבעת שקופה' או זום למרכז האחיזה",
                                                            Toast.LENGTH_SHORT
                                                        ).show()
                                                    }
                                                }
                                            }
                                            EditAddTool.POLYGON -> Unit
                                        }
                                    } else {
                                        selectedHoldId = null
                                    }
                                }
                            }
                        },
                        onLongPress = { pos ->
                            val (nx, ny) = screenTapToNorm(pos) ?: return@detectTapGestures
                            val effHitRadius = hitRadiusPx / currentZoom

                            when (currentSelectionMode) {
                                InlineSelectionMode.PICK_FLASH -> {
                                    // Magic Wand fallback right inside Flash mode for any missed tiny hold!
                                    onDetectPointDuringSelection(nx, ny, false) { added ->
                                        if (added != null) {
                                            selectedFlashOrder = selectedFlashOrder + added.id
                                            Toast.makeText(context, "אחיזה זוהתה ונוספה לבחירה!", Toast.LENGTH_SHORT).show()
                                        } else {
                                            Toast.makeText(context, "לא זוהתה אחיזה בנקודה זו", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }

                                InlineSelectionMode.PICK_FEATURES -> {
                                    onDetectPointDuringSelection(nx, ny, true) { added ->
                                        if (added != null) {
                                            selectedFeatureOrder = selectedFeatureOrder + added.id
                                        }
                                    }
                                }

                                InlineSelectionMode.PICK_ROUTE -> Unit

                                InlineSelectionMode.NONE -> {
                                    if (currentMultiDelete) return@detectTapGestures
                                    val existing = currentHolds.firstOrNull { h ->
                                        isPointInSpotlightHold(nx, ny, h, canvasSize.width.toFloat(), canvasSize.height.toFloat())
                                    } ?: currentHolds.minByOrNull { h ->
                                        hypot((h.x - nx) * canvasSize.width, (h.y - ny) * canvasSize.height)
                                    }?.takeIf { h ->
                                        hypot((h.x - nx) * canvasSize.width, (h.y - ny) * canvasSize.height) < effHitRadius
                                    }
                                    if (existing != null) {
                                        selectedHoldId = existing.id
                                        isEditMode = true
                                    } else {
                                        // Long-press in View mode opens Edit & immediately adds a clean Retro Flash Ring!
                                        val created = onAddRingHold(
                                            nx, ny,
                                            currentRingRadius,
                                            currentActiveRole,
                                            currentActiveIsFeature
                                        )
                                        selectedHoldId = created.id
                                        isEditMode = true
                                    }
                                }
                            }
                        }
                    )
                }
                // 2. Pinch-to-Zoom & Pan when zoomed in (non-blocking at 1x so screen scroll stays smooth!)
                .pointerInput(route.id) {
                    val touchSlop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var totalMove = 0f
                        var isPanningOrZooming = false
                        do {
                            val event = awaitPointerEvent()
                            val pressedCount = event.changes.count { it.pressed }
                            if (pressedCount >= 2) {
                                isPanningOrZooming = true
                                val zChange = event.calculateZoom()
                                val pChange = event.calculatePan()
                                val nextScale = (currentZoom * zChange).coerceIn(1f, 4.5f)
                                val nextPan = clampPan(currentPan + pChange, nextScale, canvasSize)
                                zoomScale = nextScale
                                panOffset = nextPan
                                event.changes.forEach { it.consume() }
                            } else if (pressedCount == 1 && currentZoom > 1.01f) {
                                val pChange = event.calculatePan()
                                totalMove += hypot(pChange.x, pChange.y)
                                if (totalMove > touchSlop || isPanningOrZooming) {
                                    val nextPan = clampPan(currentPan + pChange, currentZoom, canvasSize)
                                    val movedX = abs(nextPan.x - currentPan.x)
                                    val movedY = abs(nextPan.y - currentPan.y)
                                    val atVerticalPanLimit = movedY < 0.5f && abs(pChange.y) > abs(pChange.x) * 1.15f
                                    if (atVerticalPanLimit && !isPanningOrZooming) {
                                        // At top/bottom edge of zoomed image: hand off vertical drag to parent page scroll!
                                    } else if (movedX > 0.5f || movedY > 0.5f) {
                                        isPanningOrZooming = true
                                        panOffset = nextPan
                                        event.changes.forEach { it.consume() }
                                    }
                                }
                            } else if (isPanningOrZooming) {
                                // Consume finger-up after pan/zoom so tap detector never fires a phantom tap
                                event.changes.forEach { it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                // 3. Template hold dragging (only in Edit mode on non-photo demo walls at 1x zoom)
                .pointerInput(route.id, isEditMode, selectionMode) {
                    if (!isEditMode || selectionMode != InlineSelectionMode.NONE) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (currentZoom > 1.01f) return@awaitEachGesture
                        val (nx, ny) = screenTapToNorm(down.position) ?: return@awaitEachGesture
                        // Allow dragging both template holds AND Retro Flash Ring holds!
                        val hit = currentHolds
                            .filter { it.contour.isEmpty() || it.isRing }
                            .minByOrNull { h ->
                                hypot((h.x - nx) * canvasSize.width, (h.y - ny) * canvasSize.height)
                            }?.takeIf { h ->
                                hypot((h.x - nx) * canvasSize.width, (h.y - ny) * canvasSize.height) < hitRadiusPx * 1.15f
                            } ?: return@awaitEachGesture

                        draggingHoldId = hit.id
                        selectedHoldId = hit.id
                        try {
                            drag(down.id) { change ->
                                change.consume()
                                val hold = currentHolds.firstOrNull { it.id == hit.id } ?: return@drag
                                val (mx, my) = screenTapToNorm(change.position) ?: return@drag
                                onUpdateHold(hold.copy(x = mx.coerceIn(0.04f, 0.96f), y = my.coerceIn(0.04f, 0.96f)))
                            }
                        } finally {
                            draggingHoldId = null
                        }
                    }
                }
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = zoomScale
                        scaleY = zoomScale
                        translationX = panOffset.x
                        translationY = panOffset.y
                    }
            ) {
                when (selectionMode) {
                    InlineSelectionMode.PICK_ROUTE -> {
                        val previewHolds = when {
                            activeRouteCandidate != null && includeRouteFeatures ->
                                activeRouteCandidate.holds + detectionState.detectedFeatures
                            activeRouteCandidate != null ->
                                activeRouteCandidate.holds
                            else -> emptyList()
                        }
                        drawWallWithHighlightedHolds(
                            wallBitmap = wallImageBitmap,
                            holds = previewHolds,
                            selectedHoldId = null,
                            spotlightMode = true,
                            showStepBadges = true,
                            bgDimFactor = 0.40f,
                            roleColorBorders = roleColorBorders
                        )
                    }

                    InlineSelectionMode.PICK_FEATURES -> {
                        drawSelectableWallOverlay(
                            wallBitmap = wallImageBitmap,
                            existingHolds = route.holds,
                            candidateHolds = detectionState.detectedFeatures,
                            selectedOrder = selectedFeatureOrder,
                            bgDimFactor = 0.42f
                        )
                    }

                    InlineSelectionMode.PICK_FLASH -> {
                        drawSelectableWallOverlay(
                            wallBitmap = wallImageBitmap,
                            existingHolds = emptyList(),
                            candidateHolds = flashVisibleCandidates,
                            selectedOrder = selectedFlashOrder,
                            bgDimFactor = 0.42f
                        )
                    }

                    InlineSelectionMode.NONE -> {
                        // View mode hides step badges; Edit & Multi-Delete show them
                        drawWallWithHighlightedHolds(
                            wallBitmap = wallImageBitmap,
                            holds = route.holds,
                            selectedHoldId = selectedHoldId,
                            spotlightMode = spotlightMode,
                            showStepBadges = isEditMode || isMultiDeleteMode,
                            bgDimFactor = bgDimFactor,
                            roleColorBorders = roleColorBorders,
                            markedForDeleteIds = if (isMultiDeleteMode) markedForDeleteIds else emptySet(),
                            draftPolygonVertices = if (isEditMode && editTool == EditAddTool.POLYGON) draftPolygon else emptyList()
                        )
                    }
                }
            }

            // Floating Zoom Controls Overlay (Bottom-End corner — handy for one-handed Flash & tiny holds!)
            if (route.imageUri != null) {
                Surface(
                    color = Color(0xCC0F1419),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .border(1.dp, BorderSubtle, RoundedCornerShape(12.dp))
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
                    ) {
                        IconButton(
                            onClick = { updateZoom(zoomScale - 0.6f) },
                            enabled = zoomScale > 1.01f,
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(Icons.Rounded.ZoomOut, contentDescription = "הקטן", tint = TextPrimary, modifier = Modifier.size(18.dp))
                        }
                        Text(
                            text = "${String.format(Locale.US, "%.1f", zoomScale)}x",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (zoomScale > 1.01f) AccentCyan else TextSecondary,
                            modifier = Modifier
                                .clickable { updateZoom(1f) }
                                .padding(horizontal = 4.dp)
                        )
                        IconButton(
                            onClick = { updateZoom(zoomScale + 0.6f) },
                            enabled = zoomScale < 4.4f,
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(Icons.Rounded.ZoomIn, contentDescription = "זום אין", tint = AccentCyan, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }

        // Background dim control (only in normal spotlight view)
        if (selectionMode == InlineSelectionMode.NONE &&
            route.imageUri != null &&
            spotlightMode &&
            route.holds.any { it.contour.size >= 3 || it.isRing }
        ) {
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

        // Hold Detail / Editor card (only in normal View/Edit mode)
        if (selectionMode == InlineSelectionMode.NONE && !isMultiDeleteMode) {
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
                            route.imageUri != null && isEditMode && editTool == EditAddTool.POLYGON ->
                                "שרטוט פוליגון פיצ׳ר: הקש 3+ קודקודים סביב ווליום הקיר ולחץ 'סגור פוליגון' (או על הנקודה הירוקה הראשונה)."
                            route.imageUri != null && isEditMode && editTool == EditAddTool.RING ->
                                "טבעת שקופה (Retro Flash): הקש על כל אחיזה להבלטה מיידית בצבע התפקיד הנבחר, או גרור טבעת קיימת להזזה."
                            route.imageUri != null && isEditMode ->
                                "מטה קסם פעיל: הקש במרכז אחיזה לחילוץ צורה אוטומטי, או עבור ל'טבעת שקופה' לאחיזות קטנות/שחורות."
                            route.imageUri != null ->
                                "מצב צפייה: הקש על אחיזה לקריאת הערת Beta. אפשר לעשות זום עם שתי אצבעות או כפתורי הזום בפינת התמונה."
                            isEditMode ->
                                "מצב עריכה: הקש על הקיר להוספת אחיזה, או גרור אחיזה קיימת להזזה."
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

    // Crop dialog right after uploading/replacing a wall photo
    val newImg = pendingNewImageUri
    if (newImg != null) {
        ImageCropDialog(
            imageUri = newImg,
            loadBitmap = loadPreviewBitmap,
            confirmLabel = "חתוך וזהה מסלולים",
            skipLabel = "ללא חיתוך",
            showRescanToggle = false,
            onConfirm = { edit, _ ->
                pendingNewImageUri = null
                onAttachImage(newImg, edit)
            },
            onDismiss = { pendingNewImageUri = null }
        )
    }

    // Save Spray Wall Dialog
    if (showSaveWallDialog && route.imageUri != null) {
        var wallName by remember(route.id) { mutableStateOf(route.name) }
        AlertDialog(
            onDismissRequest = { showSaveWallDialog = false },
            containerColor = SurfaceDark,
            title = { Text("שמירה כקיר ספריי / תבנית", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "הקיר והאחיזות שממופות עליו יישמרו כדי שתוכל לבנות עליו מסלולים חדשים במהירות בלחיצה על אחיזות.",
                        fontSize = 12.sp,
                        color = TextSecondary
                    )
                    OutlinedTextField(
                        value = wallName,
                        onValueChange = { wallName = it },
                        label = { Text("שם הקיר (למשל: קיר ספריי 30°)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSaveWallDialog = false
                        onSaveRouteAsWall(wallName) { count ->
                            Toast.makeText(context, "הקיר נשמר בהצלחה עם $count אחיזות!", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AccentOrange)
                ) {
                    Text("שמור קיר", color = Color(0xFF1A0D06), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveWallDialog = false }) { Text("ביטול") }
            }
        )
    }

    // Crop dialog for editing/trimming the already-attached wall photo
    val existingImgStr = route.imageUri
    if (showCropExistingDialog && existingImgStr != null) {
        ImageCropDialog(
            imageUri = Uri.parse(existingImgStr),
            loadBitmap = loadPreviewBitmap,
            confirmLabel = "החל חיתוך",
            skipLabel = null,
            showRescanToggle = true,
            onConfirm = { edit, rescan ->
                showCropExistingDialog = false
                if (!edit.isDefault) {
                    onCropExistingImage(edit, rescan)
                }
            },
            onDismiss = { showCropExistingDialog = false }
        )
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
    val isRingHold = hold.isRing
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
                            isRingHold -> "טבעת שקופה (Retro Flash) • גרור להזזה"
                            isRealContour && hold.isWallFeature -> "פיצ׳ר / ווליום קיר (${hold.contour.size} קודקודים)"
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

                if (isRingHold) {
                    Text("גודל טבעת: ${(hold.ringRadius * 100).toInt()}%", fontSize = 12.sp, color = AccentOrange)
                    Slider(
                        value = hold.ringRadius.coerceIn(0.016f, 0.18f),
                        onValueChange = { onUpdate(hold.copy(ringRadius = it)) },
                        valueRange = 0.016f..0.18f,
                        colors = SliderDefaults.colors(thumbColor = AccentOrange, activeTrackColor = AccentOrange)
                    )
                } else if (!isRealContour) {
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
// SUB-TAB 2: MEDIA3 SLOW-MOTION VIDEO & FRAME EXTRACTION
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
