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
import com.betalab.app.model.NormPoint
import com.betalab.app.model.PoseFrame
import com.betalab.app.model.RouteStatus
import com.betalab.app.model.WallScaleEstimate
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

enum class ScanPickerMode {
    NONE,
    COLOR_ROUTES,
    WALL_FEATURES,
    FLASH_ALL_HOLDS
}

data class DetectionUiState(
    val isScanning: Boolean = false,
    val scanningMessage: String = "",
    val routeId: String? = null,
    val pickerMode: ScanPickerMode = ScanPickerMode.NONE,
    val candidates: List<DetectedRouteCandidate> = emptyList(),
    val detectedFeatures: List<Hold> = emptyList(),
    val allWallHolds: List<Hold> = emptyList(),
    val scaleEstimate: WallScaleEstimate? = null,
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
        flashAllHoldsMode: Boolean = false,
        onCreated: ((routeId: String, hasImage: Boolean) -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val savedImage = pickedImageUri?.let { repo.importImageNormalized(it) }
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
                holds = emptyList(),
                poseFrames = listOf(
                    PoseFrame(
                        id = "pf_${UUID.randomUUID().toString().take(6)}",
                        label = "פריים 1",
                        hip = NormPoint(0.50f, 0.70f),
                        leftHand = NormPoint(0.40f, 0.56f),
                        rightHand = NormPoint(0.60f, 0.56f),
                        leftFoot = NormPoint(0.42f, 0.85f),
                        rightFoot = NormPoint(0.58f, 0.85f)
                    )
                )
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

    fun attachImageToRoute(routeId: String, imageUri: Uri, autoScan: Boolean = true) {
        viewModelScope.launch(Dispatchers.IO) {
            val saved = repo.importImageNormalized(imageUri)
            if (saved != null) {
                withContext(Dispatchers.Main) {
                    updateRouteById(routeId, immediateSave = true) { it.copy(imageUri = saved) }
                    if (autoScan) {
                        scanRoutesInImage(routeId, saved)
                    }
                }
            }
        }
    }

    /**
     * Default scan: detects color-grouped routes + wall features + context scale calibration.
     */
    fun scanRoutesInImage(routeId: String, imageUriStr: String) {
        scanJob?.cancel()
        _detectionState.value = DetectionUiState(
            isScanning = true,
            scanningMessage = "מפריד מסלולים לפי צבע, מזהה פיצ׳רים ומכייל פרופורציית קיר...",
            routeId = routeId
        )
        scanJob = viewModelScope.launch(Dispatchers.IO) {
            val bitmap = repo.loadBitmapFromUriString(imageUriStr, maxEdgePx = 1024)
            val result = if (bitmap != null) {
                val res = RouteDetector.scanWallFull(bitmap)
                bitmap.recycle()
                res
            } else null

            if (!isActive) return@launch
            withContext(Dispatchers.Main) {
                if (result != null) {
                    // Persist context-estimated wall height immediately so 2D mannequin matches photo
                    updateRouteById(routeId, immediateSave = true) { route ->
                        route.copy(
                            estimatedWallHeightM = result.scaleEstimate.estimatedHeightMeters,
                            wallScaleHint = result.scaleEstimate.clueSummaryHe
                        )
                    }
                }
                val candidates = result?.routes ?: emptyList()
                val features = result?.features ?: emptyList()
                _detectionState.value = DetectionUiState(
                    isScanning = false,
                    routeId = routeId,
                    pickerMode = ScanPickerMode.COLOR_ROUTES,
                    candidates = candidates,
                    detectedFeatures = features,
                    scaleEstimate = result?.scaleEstimate,
                    errorMessage = if (candidates.isEmpty()) {
                        "לא זוהו מסלולים צבעוניים מובהקים בתמונה. אפשר להפעיל מצב Flash (כל האחיזות) או לסמן אחיזה בלחיצה ארוכה עם מטה הקסם."
                    } else null
                )
            }
        }
    }

    /**
     * On-demand scan specifically for wall features / wooden volumes (פיצ'רים).
     */
    fun scanWallFeaturesInImage(routeId: String, imageUriStr: String) {
        scanJob?.cancel()
        _detectionState.value = DetectionUiState(
            isScanning = true,
            scanningMessage = "מחפש פיצ׳רים וווליומים של הקיר...",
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
                    pickerMode = ScanPickerMode.WALL_FEATURES,
                    detectedFeatures = features,
                    errorMessage = if (features.isEmpty()) {
                        "לא זוהו פיצ׳רים בולטים אוטומטית. אפשר ללחוץ ישירות על פיצ׳ר בתמונה למטה כדי לזהות אותו נקודתית."
                    } else null
                )
            }
        }
    }

    /**
     * Opt-in Flash mode: detects ALL holds on the wall (all colors + dark/light + volumes)
     * so the user can manually tap and pick only the relevant holds.
     */
    fun scanAllHoldsFlashMode(routeId: String, imageUriStr: String) {
        scanJob?.cancel()
        _detectionState.value = DetectionUiState(
            isScanning = true,
            scanningMessage = "מצב Flash: מזהה את כל האחיזות והפיצ׳רים בקיר לבחירה חופשית...",
            routeId = routeId
        )
        scanJob = viewModelScope.launch(Dispatchers.IO) {
            val bitmap = repo.loadBitmapFromUriString(imageUriStr, maxEdgePx = 1024)
            val pair = if (bitmap != null) {
                val res = RouteDetector.detectAllHoldsOnWall(bitmap)
                bitmap.recycle()
                res
            } else null

            if (!isActive) return@launch
            withContext(Dispatchers.Main) {
                if (pair != null) {
                    updateRouteById(routeId, immediateSave = true) { route ->
                        route.copy(
                            estimatedWallHeightM = pair.second.estimatedHeightMeters,
                            wallScaleHint = pair.second.clueSummaryHe
                        )
                    }
                }
                val allHolds = pair?.first ?: emptyList()
                _detectionState.value = DetectionUiState(
                    isScanning = false,
                    routeId = routeId,
                    pickerMode = ScanPickerMode.FLASH_ALL_HOLDS,
                    allWallHolds = allHolds,
                    scaleEstimate = pair?.second,
                    errorMessage = if (allHolds.isEmpty()) {
                        "לא זוהו אחיזות בתמונה. נסה לצלם בתאורה ברורה יותר או לסמן בלחיצה ארוכה."
                    } else null
                )
            }
        }
    }

    /**
     * Context-based auto-calibration for the 2D mannequin size (mat + holds + average wall height).
     */
    fun recalibrateMannequinToWall(routeId: String, onDone: (String) -> Unit) {
        val route = _db.value.routes.firstOrNull { it.id == routeId } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val bitmap = route.imageUri?.let { repo.loadBitmapFromUriString(it, maxEdgePx = 900) }
            val estimate = RouteDetector.estimateWallScale(bitmap, route.holds)
            bitmap?.recycle()
            withContext(Dispatchers.Main) {
                updateRouteById(routeId, immediateSave = true) { r ->
                    r.copy(
                        estimatedWallHeightM = estimate.estimatedHeightMeters,
                        mannequinScale = 1.0f,
                        wallScaleHint = estimate.clueSummaryHe
                    )
                }
                onDone(estimate.clueSummaryHe)
            }
        }
    }

    fun updateMannequinScale(routeId: String, scale: Float) {
        val clamped = scale.coerceIn(0.4f, 2.2f)
        updateRouteById(routeId) { it.copy(mannequinScale = clamped) }
    }

    fun applyDetectedCandidate(
        routeId: String,
        candidate: DetectedRouteCandidate,
        extraFeatures: List<Hold> = emptyList()
    ) {
        val scaleEst = _detectionState.value.scaleEstimate
        val mergedHolds = (candidate.holds + extraFeatures).mapIndexed { i, h ->
            h.copy(stepOrder = i + 1)
        }
        updateRouteById(routeId, immediateSave = true) { route ->
            val updatedFrames = buildSmartInitialPoseIfPlaceholder(route, mergedHolds, scaleEst?.estimatedHeightMeters ?: route.estimatedWallHeightM)
            route.copy(
                holds = mergedHolds,
                poseFrames = updatedFrames,
                estimatedWallHeightM = scaleEst?.estimatedHeightMeters ?: route.estimatedWallHeightM,
                mannequinScale = 1.0f,
                wallScaleHint = scaleEst?.clueSummaryHe ?: route.wallScaleHint
            )
        }
        dismissDetectionPicker()
    }

    fun applySelectedFeatures(routeId: String, selectedFeatures: List<Hold>) {
        if (selectedFeatures.isEmpty()) {
            dismissDetectionPicker()
            return
        }
        updateRouteById(routeId, immediateSave = true) { route ->
            val maxStep = route.holds.maxOfOrNull { it.stepOrder } ?: 0
            val numbered = selectedFeatures.mapIndexed { idx, f ->
                f.copy(stepOrder = maxStep + idx + 1, isWallFeature = true, shape = HoldShape.VOLUME)
            }
            route.copy(holds = route.holds + numbered)
        }
        dismissDetectionPicker()
    }

    fun applyFlashSelectedHolds(routeId: String, selectedHolds: List<Hold>) {
        val scaleEst = _detectionState.value.scaleEstimate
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
            val updatedFrames = buildSmartInitialPoseIfPlaceholder(route, ordered, scaleEst?.estimatedHeightMeters ?: route.estimatedWallHeightM)
            route.copy(
                holds = ordered,
                poseFrames = updatedFrames,
                estimatedWallHeightM = scaleEst?.estimatedHeightMeters ?: route.estimatedWallHeightM,
                mannequinScale = 1.0f,
                wallScaleHint = scaleEst?.clueSummaryHe ?: route.wallScaleHint
            )
        }
        dismissDetectionPicker()
    }

    /**
     * When a new route only has the default placeholder pose frame, repositions the climber
     * around the lowest holds of the detected route in realistic wall proportions.
     */
    private fun buildSmartInitialPoseIfPlaceholder(
        route: ClimbingRoute,
        holds: List<Hold>,
        wallHeightM: Float
    ): List<PoseFrame> {
        if (route.poseFrames.size > 1 || holds.size < 2) return route.poseFrames
        val sortedByBottom = holds.sortedByDescending { it.y }
        val hFrac = ((_db.value.profile.heightCm / 100f) / wallHeightM.coerceIn(2.0f, 7.0f)).coerceIn(0.22f, 0.72f)

        val footAnchor = sortedByBottom.first()
        val handAnchor = sortedByBottom.firstOrNull { it.y < footAnchor.y - hFrac * 0.25f } ?: sortedByBottom.getOrElse(1) { footAnchor }

        val centerX = ((footAnchor.x + handAnchor.x) * 0.5f).coerceIn(0.18f, 0.82f)
        val footY = (footAnchor.y).coerceIn(0.45f, 0.92f)
        val hipY = (footY - hFrac * 0.36f).coerceIn(0.25f, 0.85f)
        val handY = (hipY - hFrac * 0.36f).coerceIn(0.10f, 0.75f)
        val spreadX = (hFrac * 0.16f).coerceIn(0.05f, 0.14f)

        val smartFrame = PoseFrame(
            id = route.poseFrames.firstOrNull()?.id ?: "pf_${UUID.randomUUID().toString().take(6)}",
            label = "עמידת פתיחה",
            hip = NormPoint(centerX, hipY),
            leftHand = NormPoint((centerX - spreadX).coerceIn(0.08f, 0.92f), handY),
            rightHand = NormPoint((centerX + spreadX).coerceIn(0.08f, 0.92f), handY),
            leftFoot = NormPoint((centerX - spreadX * 0.8f).coerceIn(0.08f, 0.92f), footY),
            rightFoot = NormPoint((centerX + spreadX * 0.8f).coerceIn(0.08f, 0.92f), footY)
        )
        return listOf(smartFrame)
    }

    fun dismissDetectionPicker() {
        scanJob?.cancel()
        _detectionState.value = DetectionUiState()
    }

    /**
     * Magic Wand segmentation on a photo (supports both regular holds and large wall volumes).
     */
    fun addHoldSmart(
        routeId: String,
        normX: Float,
        normY: Float,
        featureMode: Boolean = false,
        onResult: (Hold?) -> Unit
    ) {
        val route = _db.value.routes.firstOrNull { it.id == routeId }
        val nextStep = (route?.holds?.maxOfOrNull { it.stepOrder } ?: 0) + 1
        val imageUri = route?.imageUri

        if (imageUri == null) {
            val manual = addHold(routeId, normX, normY, isFeature = featureMode)
            onResult(manual)
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            val bitmap = repo.loadBitmapFromUriString(imageUri, maxEdgePx = 1024)
            val detected = if (bitmap != null) {
                val h = RouteDetector.detectHoldAtPoint(bitmap, normX, normY, nextStep, featureMode = featureMode)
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
     * Detects a single feature at a point inside the FeaturesPickerDialog (without saving yet).
     */
    fun detectSingleFeatureForPicker(
        imageUriStr: String,
        normX: Float,
        normY: Float,
        onResult: (Hold?) -> Unit
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val bitmap = repo.loadBitmapFromUriString(imageUriStr, maxEdgePx = 1024)
            val feat = if (bitmap != null) {
                val h = RouteDetector.detectHoldAtPoint(bitmap, normX, normY, nextStepOrder = 1, featureMode = true)
                bitmap.recycle()
                h
            } else null
            withContext(Dispatchers.Main) {
                if (feat != null) {
                    _detectionState.value = _detectionState.value.copy(
                        detectedFeatures = _detectionState.value.detectedFeatures + feat
                    )
                }
                onResult(feat)
            }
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
        return repo.loadBitmapFromUriString(uriStr, maxEdgePx = 1400)
    }

    fun addHold(routeId: String, normX: Float, normY: Float, isFeature: Boolean = false): Hold {
        val route = _db.value.routes.firstOrNull { it.id == routeId }
        val nextStep = (route?.holds?.maxOfOrNull { it.stepOrder } ?: 0) + 1
        val defaultColor = if (isFeature) "#D97706" else (route?.holds?.lastOrNull()?.colorHex ?: "#E74C3C")
        val newHold = Hold(
            id = "h_${UUID.randomUUID().toString().take(6)}",
            x = normX.coerceIn(0.04f, 0.96f),
            y = normY.coerceIn(0.04f, 0.96f),
            role = HoldRole.HAND,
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

    fun deleteHold(routeId: String, holdId: String) {
        updateRouteById(routeId, immediateSave = true) { route ->
            route.copy(holds = route.holds.filterNot { it.id == holdId })
        }
    }

    fun updatePoseFrame(routeId: String, frameIndex: Int, updated: PoseFrame) {
        updateRouteById(routeId) { route ->
            val list = route.poseFrames.toMutableList()
            if (list.isEmpty()) {
                list.add(updated)
            } else if (frameIndex in list.indices) {
                list[frameIndex] = updated
            }
            route.copy(poseFrames = list)
        }
    }

    fun addPoseFrame(routeId: String, baseFrame: PoseFrame) {
        updateRouteById(routeId, immediateSave = true) { route ->
            val nextIdx = route.poseFrames.size + 1
            val newFrame = baseFrame.copy(
                id = "pf_${UUID.randomUUID().toString().take(6)}",
                label = "שלב $nextIdx"
            )
            route.copy(poseFrames = route.poseFrames + newFrame)
        }
    }

    fun deletePoseFrame(routeId: String, frameIndex: Int) {
        updateRouteById(routeId, immediateSave = true) { route ->
            if (route.poseFrames.size <= 1) return@updateRouteById route
            val list = route.poseFrames.toMutableList()
            if (frameIndex in list.indices) {
                list.removeAt(frameIndex)
            }
            route.copy(poseFrames = list)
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
