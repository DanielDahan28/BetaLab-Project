package com.betalab.app.viewmodel

import android.app.Application
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.betalab.app.data.RouteRepository
import com.betalab.app.model.BetaLabDatabase
import com.betalab.app.model.ClimberProfile
import com.betalab.app.model.ClimbingRoute
import com.betalab.app.model.DetectedRouteCandidate
import com.betalab.app.model.Hold
import com.betalab.app.model.HoldRole
import com.betalab.app.model.HoldShape
import com.betalab.app.model.ImageEditParams
import com.betalab.app.model.NormPoint
import com.betalab.app.model.RouteStatus
import com.betalab.app.model.SavedWall
import com.betalab.app.vision.RouteDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

enum class InlineSelectionMode {
    NONE,
    PICK_ROUTE,
    PICK_FEATURES,
    PICK_FLASH
}

data class DetectionUiState(
    val isScanning: Boolean = false,
    val scanningMessage: String = "",
    val routeId: String? = null,
    val selectionMode: InlineSelectionMode = InlineSelectionMode.NONE,
    val candidates: List<DetectedRouteCandidate> = emptyList(),
    val detectedFeatures: List<Hold> = emptyList(),
    val allWallHolds: List<Hold> = emptyList(),
    val errorMessage: String? = null
)

class BetaLabViewModel(application: Application) : AndroidViewModel(application) {

    private val repo = RouteRepository(application.applicationContext)

    private val _db = MutableStateFlow(repo.loadDatabase())
    val db: StateFlow<BetaLabDatabase> = _db.asStateFlow()

    private val _selectedRouteId = MutableStateFlow(_db.value.routes.firstOrNull()?.id)
    val selectedRouteId: StateFlow<String?> = _selectedRouteId.asStateFlow()

    private val _detectionState = MutableStateFlow(DetectionUiState())
    val detectionState: StateFlow<DetectionUiState> = _detectionState.asStateFlow()

    private var saveJob: Job? = null
    private var scanJob: Job? = null

    fun selectRoute(routeId: String) {
        if (_selectedRouteId.value != routeId) {
            dismissSelectionMode()
        }
        _selectedRouteId.value = routeId
    }

    private fun scheduleSave(snapshot: BetaLabDatabase, immediate: Boolean = false) {
        saveJob?.cancel()
        saveJob = viewModelScope.launch(Dispatchers.IO) {
            if (!immediate) delay(300L)
            repo.saveDatabase(snapshot)
        }
    }

    private fun updateDatabase(
        immediateSave: Boolean = false,
        transform: (BetaLabDatabase) -> BetaLabDatabase
    ): BetaLabDatabase {
        val next = _db.updateAndGet(transform)
        scheduleSave(next, immediate = immediateSave)
        return next
    }

    private fun updateRouteById(
        routeId: String,
        immediateSave: Boolean = false,
        transform: (ClimbingRoute) -> ClimbingRoute
    ) {
        updateDatabase(immediateSave = immediateSave) { state ->
            state.copy(
                routes = state.routes.map { if (it.id == routeId) transform(it) else it }
            )
        }
    }

    fun addRoute(
        name: String,
        location: String,
        grade: String,
        wallAngleDeg: Int,
        date: String,
        status: RouteStatus,
        notes: String,
        pickedImageUri: Uri?,
        pickedVideoUri: Uri?,
        imageEdit: ImageEditParams = ImageEditParams(),
        flashAllHoldsMode: Boolean = false,
        onCreated: ((routeId: String, hasImage: Boolean) -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val savedImage = pickedImageUri?.let { repo.importImageNormalized(it, edit = imageEdit) }
            val savedVideo = pickedVideoUri?.let { uri ->
                val persisted = runCatching {
                    getApplication<Application>().contentResolver.takePersistableUriPermission(
                        uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                    uri.toString()
                }.getOrNull()
                persisted ?: repo.copyMediaToInternal(uri, "vid", "mp4")
            }

            val newRoute = ClimbingRoute(
                id = "route_${UUID.randomUUID().toString().take(8)}",
                name = name.ifBlank { "מסלול חדש" },
                location = location.ifBlank { "מכון טיפוס" },
                grade = grade,
                wallAngleDeg = wallAngleDeg,
                date = date,
                status = status,
                notes = notes,
                imageUri = savedImage,
                videoUri = savedVideo,
                holds = emptyList()
            )
            withContext(Dispatchers.Main) {
                updateDatabase(immediateSave = true) { state ->
                    state.copy(routes = listOf(newRoute) + state.routes)
                }
                _selectedRouteId.value = newRoute.id
                onCreated?.invoke(newRoute.id, savedImage != null)
                if (savedImage != null) {
                    if (flashAllHoldsMode) {
                        scanAllHoldsFlashMode(newRoute.id, savedImage)
                    } else {
                        scanRoutesInImage(newRoute.id, savedImage)
                    }
                }
            }
        }
    }

    fun deleteRoute(routeId: String) {
        val next = updateDatabase(immediateSave = true) { state ->
            state.copy(routes = state.routes.filterNot { it.id == routeId })
        }
        if (_selectedRouteId.value == routeId) {
            _selectedRouteId.value = next.routes.firstOrNull()?.id
            dismissSelectionMode()
        }
    }

    fun attachVideoToRoute(routeId: String, videoUri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val saved = runCatching {
                getApplication<Application>().contentResolver.takePersistableUriPermission(
                    videoUri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                videoUri.toString()
            }.getOrNull() ?: repo.copyMediaToInternal(videoUri, "vid", "mp4")

            if (saved != null) {
                withContext(Dispatchers.Main) {
                    updateRouteById(routeId, immediateSave = true) { it.copy(videoUri = saved) }
                }
            }
        }
    }

    fun attachImageToRoute(
        routeId: String,
        imageUri: Uri,
        edit: ImageEditParams = ImageEditParams(),
        autoScan: Boolean = true
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val saved = repo.importImageNormalized(imageUri, edit = edit)
            if (saved != null) {
                withContext(Dispatchers.Main) {
                    updateRouteById(routeId, immediateSave = true) { it.copy(imageUri = saved, holds = emptyList()) }
                    if (autoScan) {
                        scanRoutesInImage(routeId, saved)
                    }
                }
            }
        }
    }

    /**
     * Crops/edits the route's existing photo.
     * - If rescan == true: clears old holds and runs automatic detection on the cropped region.
     * - If rescan == false & rotationDeg == 0: remaps existing hold centroids & contours accurately into the crop box!
     */
    fun cropExistingRouteImage(
        routeId: String,
        edit: ImageEditParams,
        rescan: Boolean
    ) {
        val current = _db.value.routes.firstOrNull { it.id == routeId } ?: return
        val srcStr = current.imageUri ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val saved = repo.importImageNormalized(Uri.parse(srcStr), edit = edit)
            if (saved != null) {
                withContext(Dispatchers.Main) {
                    updateRouteById(routeId, immediateSave = true) { route ->
                        val nextHolds = if (rescan || (edit.rotationDeg % 360) != 0) {
                            emptyList()
                        } else {
                            val wSpan = (edit.right - edit.left).coerceAtLeast(0.05f)
                            val hSpan = (edit.bottom - edit.top).coerceAtLeast(0.05f)
                            val remapped = route.holds.mapNotNull { h ->
                                val nx = (h.x - edit.left) / wSpan
                                val ny = (h.y - edit.top) / hSpan
                                if (nx !in 0f..1f || ny !in 0f..1f) return@mapNotNull null
                                val newContour = h.contour.map { pt ->
                                    NormPoint(
                                        x = ((pt.x - edit.left) / wSpan).coerceIn(0.002f, 0.998f),
                                        y = ((pt.y - edit.top) / hSpan).coerceIn(0.002f, 0.998f)
                                    )
                                }
                                val scaleFactor = 1f / minOf(wSpan, hSpan).coerceAtLeast(0.15f)
                                h.copy(
                                    x = nx.coerceIn(0.01f, 0.99f),
                                    y = ny.coerceIn(0.01f, 0.99f),
                                    contour = newContour,
                                    ringRadius = if (h.isRing) (h.ringRadius * scaleFactor).coerceIn(0.014f, 0.22f) else h.ringRadius
                                )
                            }
                            renumberHolds(remapped)
                        }
                        route.copy(imageUri = saved, holds = nextHolds)
                    }
                    if (rescan) {
                        scanRoutesInImage(routeId, saved)
                    }
                }
            }
        }
    }

    fun loadPreviewBitmap(uri: Uri): Bitmap? {
        return repo.loadBitmapFromUri(uri, maxEdgePx = 1400)
    }

    /**
     * Scans photo at high resolution (680px) to find spatially separated color routes + features,
     * opening inline route-selection mode directly on the main canvas.
     */
    fun scanRoutesInImage(routeId: String, imageUriStr: String) {
        scanJob?.cancel()
        _detectionState.value = DetectionUiState(
            isScanning = true,
            scanningMessage = "סורק ברזולוציה גבוהה ומפריד מסלולים...",
            routeId = routeId
        )
        scanJob = viewModelScope.launch(Dispatchers.IO) {
            val bitmap = repo.loadBitmapFromUriString(imageUriStr, maxEdgePx = 1280)
            val result = if (bitmap != null) {
                val res = RouteDetector.scanWallFull(bitmap)
                bitmap.recycle()
                res
            } else null

            if (!isActive) return@launch
            withContext(Dispatchers.Main) {
                val candidates = result?.routes ?: emptyList()
                val features = result?.features ?: emptyList()
                _detectionState.value = DetectionUiState(
                    isScanning = false,
                    routeId = routeId,
                    selectionMode = InlineSelectionMode.PICK_ROUTE,
                    candidates = candidates,
                    detectedFeatures = features,
                    errorMessage = if (candidates.isEmpty()) {
                        "לא זוהו מסלולים צבעוניים מובהקים בתמונה. נסה מצב Flash (כל האחיזות) או סימון במטה קסם."
                    } else null
                )
            }
        }
    }

    /**
     * Scans wall features / volumes and opens inline feature selection directly on the main canvas.
     */
    fun scanWallFeaturesInImage(routeId: String, imageUriStr: String) {
        scanJob?.cancel()
        _detectionState.value = DetectionUiState(
            isScanning = true,
            scanningMessage = "מחפש פיצ׳רים וווליומים בקיר...",
            routeId = routeId
        )
        scanJob = viewModelScope.launch(Dispatchers.IO) {
            val bitmap = repo.loadBitmapFromUriString(imageUriStr, maxEdgePx = 1024)
            val features = if (bitmap != null) {
                val res = RouteDetector.detectWallFeatures(bitmap)
                bitmap.recycle()
                res
            } else emptyList()

            if (!isActive) return@launch
            withContext(Dispatchers.Main) {
                _detectionState.value = DetectionUiState(
                    isScanning = false,
                    routeId = routeId,
                    selectionMode = InlineSelectionMode.PICK_FEATURES,
                    detectedFeatures = features,
                    errorMessage = if (features.isEmpty()) {
                        "לא זוהו פיצ׳רים אוטומטית — הקש ישירות על פיצ׳ר בקיר כדי לזהות ולהוסיף אותו."
                    } else null
                )
            }
        }
    }

    /**
     * Opt-in Flash mode: detects all holds on the wall at high resolution and opens inline
     * zoomable selection mode directly on the main canvas.
     */
    fun scanAllHoldsFlashMode(routeId: String, imageUriStr: String) {
        scanJob?.cancel()
        _detectionState.value = DetectionUiState(
            isScanning = true,
            scanningMessage = "מצב Flash: מזהה את כל האחיזות (גדולות וקטנות) בקיר...",
            routeId = routeId
        )
        scanJob = viewModelScope.launch(Dispatchers.IO) {
            val bitmap = repo.loadBitmapFromUriString(imageUriStr, maxEdgePx = 1280)
            val allHolds = if (bitmap != null) {
                val res = RouteDetector.detectAllHoldsOnWall(bitmap)
                bitmap.recycle()
                res
            } else emptyList()

            if (!isActive) return@launch
            withContext(Dispatchers.Main) {
                _detectionState.value = DetectionUiState(
                    isScanning = false,
                    routeId = routeId,
                    selectionMode = InlineSelectionMode.PICK_FLASH,
                    allWallHolds = allHolds,
                    errorMessage = if (allHolds.isEmpty()) {
                        "לא זוהו אחיזות בקיר. אפשר לבצע לחיצה ארוכה על כל אחיזה כדי לזהות אותה נקודתית."
                    } else null
                )
            }
        }
    }

    fun applyDetectedCandidate(
        routeId: String,
        candidate: DetectedRouteCandidate,
        extraFeatures: List<Hold> = emptyList()
    ) {
        val mergedHolds = (candidate.holds + extraFeatures).mapIndexed { i, h ->
            h.copy(stepOrder = i + 1)
        }
        updateRouteById(routeId, immediateSave = true) { route ->
            route.copy(holds = mergedHolds)
        }
        dismissSelectionMode()
    }

    fun applySelectedFeatures(routeId: String, selectedFeatures: List<Hold>) {
        if (selectedFeatures.isEmpty()) {
            dismissSelectionMode()
            return
        }
        updateRouteById(routeId, immediateSave = true) { route ->
            val maxStep = route.holds.maxOfOrNull { it.stepOrder } ?: 0
            val numbered = selectedFeatures.mapIndexed { idx, f ->
                f.copy(stepOrder = maxStep + idx + 1, isWallFeature = true, shape = HoldShape.VOLUME)
            }
            route.copy(holds = route.holds + numbered)
        }
        dismissSelectionMode()
    }

    fun applyFlashSelectedHolds(routeId: String, selectedHolds: List<Hold>) {
        val ordered = selectedHolds.mapIndexed { idx, h ->
            val role = when {
                h.isWallFeature -> HoldRole.HAND
                idx == 0 -> HoldRole.START
                idx == selectedHolds.lastIndex && selectedHolds.size >= 3 -> HoldRole.FINISH
                else -> HoldRole.HAND
            }
            h.copy(stepOrder = idx + 1, role = role)
        }
        updateRouteById(routeId, immediateSave = true) { route ->
            route.copy(holds = ordered)
        }
        dismissSelectionMode()
    }

    fun dismissSelectionMode() {
        scanJob?.cancel()
        _detectionState.value = DetectionUiState()
    }

    /**
     * Detects a single missed hold or feature during inline PICK_FEATURES or PICK_FLASH mode.
     */
    fun detectPointDuringSelection(
        imageUriStr: String,
        normX: Float,
        normY: Float,
        featureMode: Boolean,
        onResult: (Hold?) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val bitmap = repo.loadBitmapFromUriString(imageUriStr, maxEdgePx = 1280)
            val detected = if (bitmap != null) {
                val h = RouteDetector.detectHoldAtPoint(bitmap, normX, normY, nextStepOrder = 1, featureMode = featureMode)
                bitmap.recycle()
                h
            } else null

            withContext(Dispatchers.Main) {
                if (detected != null) {
                    val cur = _detectionState.value
                    _detectionState.value = when (cur.selectionMode) {
                        InlineSelectionMode.PICK_FEATURES -> cur.copy(detectedFeatures = cur.detectedFeatures + detected)
                        InlineSelectionMode.PICK_FLASH -> cur.copy(allWallHolds = cur.allWallHolds + detected)
                        else -> cur
                    }
                }
                onResult(detected)
            }
        }
    }

    fun addHoldSmart(
        routeId: String,
        normX: Float,
        normY: Float,
        role: HoldRole = HoldRole.HAND,
        featureMode: Boolean = false,
        onResult: (Hold?) -> Unit
    ) {
        val route = _db.value.routes.firstOrNull { it.id == routeId }
        val nextStep = (route?.holds?.maxOfOrNull { it.stepOrder } ?: 0) + 1
        val imageUri = route?.imageUri

        if (imageUri == null) {
            val manual = addHold(routeId, normX, normY, role = role, isFeature = featureMode)
            onResult(manual)
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            val bitmap = repo.loadBitmapFromUriString(imageUri, maxEdgePx = 1280)
            val detected = if (bitmap != null) {
                val h = RouteDetector.detectHoldAtPoint(
                    bitmap = bitmap,
                    normX = normX,
                    normY = normY,
                    nextStepOrder = nextStep,
                    role = role,
                    featureMode = featureMode
                )
                bitmap.recycle()
                h
            } else null

            withContext(Dispatchers.Main) {
                if (detected != null) {
                    updateRouteById(routeId, immediateSave = true) { r ->
                        r.copy(holds = r.holds + detected)
                    }
                    onResult(detected)
                } else {
                    onResult(null)
                }
            }
        }
    }

    /**
     * Retro Flash Ring Tool: instantly places a clean transparent circular spotlight hold.
     */
    fun addRingHold(
        routeId: String,
        normX: Float,
        normY: Float,
        ringRadius: Float,
        role: HoldRole,
        isFeature: Boolean
    ): Hold {
        val route = _db.value.routes.firstOrNull { it.id == routeId }
        val nextStep = (route?.holds?.maxOfOrNull { it.stepOrder } ?: 0) + 1
        val newHold = Hold(
            id = "ring_${UUID.randomUUID().toString().take(6)}",
            x = normX.coerceIn(0.02f, 0.98f),
            y = normY.coerceIn(0.02f, 0.98f),
            role = role,
            shape = when {
                isFeature -> HoldShape.VOLUME
                role == HoldRole.FOOT -> HoldShape.FOOTHOLD
                else -> HoldShape.JUG
            },
            colorHex = if (isFeature) "#F97316" else "#38BDF8",
            stepOrder = nextStep,
            note = if (isFeature) "פיצ׳ר / ווליום קיר" else "",
            isWallFeature = isFeature,
            isRing = true,
            ringRadius = ringRadius.coerceIn(0.016f, 0.18f)
        )
        updateRouteById(routeId, immediateSave = true) { it.copy(holds = it.holds + newHold) }
        return newHold
    }

    /**
     * Manual Feature Polygon Tool: creates a crisp sharp-edged wall volume from 3+ tapped vertices.
     */
    fun addPolygonFeature(
        routeId: String,
        vertices: List<NormPoint>,
        role: HoldRole = HoldRole.HAND,
        isFeature: Boolean = true
    ): Hold? {
        if (vertices.size < 3) return null
        val route = _db.value.routes.firstOrNull { it.id == routeId }
        val nextStep = (route?.holds?.maxOfOrNull { it.stepOrder } ?: 0) + 1
        val cx = (vertices.sumOf { it.x.toDouble() } / vertices.size).toFloat().coerceIn(0.02f, 0.98f)
        val cy = (vertices.sumOf { it.y.toDouble() } / vertices.size).toFloat().coerceIn(0.02f, 0.98f)
        val newHold = Hold(
            id = "poly_${UUID.randomUUID().toString().take(6)}",
            x = cx,
            y = cy,
            role = role,
            shape = if (isFeature) HoldShape.VOLUME else HoldShape.JUG,
            colorHex = if (isFeature) "#F97316" else "#38BDF8",
            stepOrder = nextStep,
            note = if (isFeature) "פיצ׳ר / ווליום קיר" else "",
            contour = vertices,
            isWallFeature = isFeature,
            isSharpPolygon = true
        )
        updateRouteById(routeId, immediateSave = true) { it.copy(holds = it.holds + newHold) }
        return newHold
    }

    /**
     * Saves the current route's photo & mapped holds as a reusable Spray Wall template.
     * If the route currently has fewer than 3 holds, scans all holds on the wall automatically.
     */
    fun saveRouteAsWall(routeId: String, wallName: String, onDone: (Int) -> Unit) {
        val route = _db.value.routes.firstOrNull { it.id == routeId } ?: return
        val imageUri = route.imageUri ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val baseHolds = if (route.holds.size >= 4) {
                route.holds
            } else {
                val bmp = repo.loadBitmapFromUriString(imageUri, maxEdgePx = 1280)
                val detected = if (bmp != null) {
                    val res = RouteDetector.detectAllHoldsOnWall(bmp)
                    bmp.recycle()
                    res
                } else emptyList()
                (route.holds + detected).distinctBy { "${(it.x * 40).toInt()}_${(it.y * 40).toInt()}" }
            }
            val savedWall = SavedWall(
                id = "wall_${UUID.randomUUID().toString().take(8)}",
                name = wallName.ifBlank { route.name },
                location = route.location,
                wallAngleDeg = route.wallAngleDeg,
                imageUri = imageUri,
                holds = baseHolds.mapIndexed { i, h -> h.copy(id = "wh_${i}_${UUID.randomUUID().toString().take(4)}", stepOrder = i + 1, note = "") },
                createdDate = route.date
            )
            withContext(Dispatchers.Main) {
                updateDatabase(immediateSave = true) { state ->
                    state.copy(savedWalls = listOf(savedWall) + state.savedWalls)
                }
                onDone(savedWall.holds.size)
            }
        }
    }

    fun deleteSavedWall(wallId: String) {
        updateDatabase(immediateSave = true) { state ->
            state.copy(savedWalls = state.savedWalls.filterNot { it.id == wallId })
        }
    }

    /**
     * Creates a new route directly on a pre-mapped Saved Spray Wall and opens instant tap selection!
     */
    fun createRouteFromSavedWall(
        wallId: String,
        name: String,
        grade: String,
        date: String,
        status: RouteStatus,
        notes: String,
        onCreated: (String) -> Unit
    ) {
        val wall = _db.value.savedWalls.firstOrNull { it.id == wallId } ?: return
        val newRoute = ClimbingRoute(
            id = "route_${UUID.randomUUID().toString().take(8)}",
            name = name.ifBlank { "מסלול על ${wall.name}" },
            location = wall.location,
            grade = grade,
            wallAngleDeg = wall.wallAngleDeg,
            date = date,
            status = status,
            notes = notes,
            imageUri = wall.imageUri,
            videoUri = null,
            holds = emptyList()
        )
        updateDatabase(immediateSave = true) { state ->
            state.copy(routes = listOf(newRoute) + state.routes)
        }
        _selectedRouteId.value = newRoute.id
        onCreated(newRoute.id)
        if (wall.holds.isNotEmpty()) {
            _detectionState.value = DetectionUiState(
                isScanning = false,
                routeId = newRoute.id,
                selectionMode = InlineSelectionMode.PICK_FLASH,
                allWallHolds = wall.holds
            )
        } else {
            scanAllHoldsFlashMode(newRoute.id, wall.imageUri)
        }
    }

    fun extractVideoFrameAsBackground(
        routeId: String,
        videoUriStr: String,
        positionMs: Long,
        onResult: (Boolean) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>().applicationContext
            val retriever = MediaMetadataRetriever()
            val savedUri = try {
                retriever.setDataSource(context, Uri.parse(videoUriStr))
                val timeUs = positionMs.coerceAtLeast(0L) * 1000L
                val bitmap = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                if (bitmap != null) {
                    val dir = File(context.filesDir, "frames").apply { mkdirs() }
                    val file = File(dir, "frame_${System.currentTimeMillis()}.jpg")
                    FileOutputStream(file).use { out ->
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                    }
                    bitmap.recycle()
                    Uri.fromFile(file).toString()
                } else null
            } catch (_: Exception) {
                null
            } finally {
                runCatching { retriever.release() }
            }

            withContext(Dispatchers.Main) {
                if (savedUri != null) {
                    updateRouteById(routeId, immediateSave = true) { it.copy(imageUri = savedUri) }
                    onResult(true)
                    scanRoutesInImage(routeId, savedUri)
                } else {
                    onResult(false)
                }
            }
        }
    }

    fun loadWallBitmap(uriStr: String): Bitmap? {
        return repo.loadBitmapFromUriString(uriStr, maxEdgePx = 1500)
    }

    fun addHold(routeId: String, normX: Float, normY: Float, role: HoldRole = HoldRole.HAND, isFeature: Boolean = false): Hold {
        val route = _db.value.routes.firstOrNull { it.id == routeId }
        val nextStep = (route?.holds?.maxOfOrNull { it.stepOrder } ?: 0) + 1
        val defaultColor = if (isFeature) "#D97706" else (route?.holds?.lastOrNull()?.colorHex ?: "#E74C3C")
        val newHold = Hold(
            id = "h_${UUID.randomUUID().toString().take(6)}",
            x = normX.coerceIn(0.04f, 0.96f),
            y = normY.coerceIn(0.04f, 0.96f),
            role = role,
            shape = if (isFeature) HoldShape.VOLUME else HoldShape.JUG,
            colorHex = defaultColor,
            rotationDeg = 0f,
            scale = if (isFeature) 1.35f else 1.0f,
            stepOrder = nextStep,
            note = if (isFeature) "פיצ׳ר / ווליום קיר" else "",
            isWallFeature = isFeature
        )
        updateRouteById(routeId, immediateSave = true) { it.copy(holds = it.holds + newHold) }
        return newHold
    }

    fun updateHold(routeId: String, updated: Hold) {
        updateRouteById(routeId) { route ->
            route.copy(holds = route.holds.map { if (it.id == updated.id) updated else it })
        }
    }

    private fun renumberHolds(holds: List<Hold>): List<Hold> {
        return holds
            .sortedBy { it.stepOrder }
            .mapIndexed { idx, h -> h.copy(stepOrder = idx + 1) }
    }

    fun deleteHold(routeId: String, holdId: String) {
        updateRouteById(routeId, immediateSave = true) { route ->
            val remaining = route.holds.filterNot { it.id == holdId }
            route.copy(holds = renumberHolds(remaining))
        }
    }

    fun deleteHolds(routeId: String, holdIds: Set<String>) {
        if (holdIds.isEmpty()) return
        updateRouteById(routeId, immediateSave = true) { route ->
            val remaining = route.holds.filterNot { it.id in holdIds }
            route.copy(holds = renumberHolds(remaining))
        }
    }

    fun updateProfile(profile: ClimberProfile) {
        updateDatabase { it.copy(profile = profile) }
    }

    fun importJsonBackup(rawText: String): Boolean {
        val parsed = repo.parseJsonBackup(rawText) ?: return false
        _db.value = parsed
        _selectedRouteId.value = parsed.routes.firstOrNull()?.id
        scheduleSave(parsed, immediate = true)
        return true
    }

    fun resetDemoData() {
        val fresh = repo.createDefaultDatabase()
        _db.value = fresh
        _selectedRouteId.value = fresh.routes.firstOrNull()?.id
        scheduleSave(fresh, immediate = true)
    }

    fun exportJsonString(): String = repo.exportJson(_db.value)
}
