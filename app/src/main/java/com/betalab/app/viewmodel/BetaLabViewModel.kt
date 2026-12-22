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
import com.betalab.app.vision.RouteDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class DetectionUiState(
    val isScanning: Boolean = false,
    val routeId: String? = null,
    val candidates: List<DetectedRouteCandidate> = emptyList(),
    val showPicker: Boolean = false,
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
                        hip = NormPoint(0.50f, 0.68f),
                        leftHand = NormPoint(0.36f, 0.48f),
                        rightHand = NormPoint(0.64f, 0.48f),
                        leftFoot = NormPoint(0.38f, 0.85f),
                        rightFoot = NormPoint(0.62f, 0.85f)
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
                    scanRoutesInImage(newRoute.id, savedImage)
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

    fun scanRoutesInImage(routeId: String, imageUriStr: String) {
        scanJob?.cancel()
        _detectionState.value = DetectionUiState(isScanning = true, routeId = routeId)
        scanJob = viewModelScope.launch(Dispatchers.IO) {
            val bitmap = repo.loadBitmapFromUriString(imageUriStr, maxEdgePx = 1024)
            val candidates = if (bitmap != null) {
                val res = RouteDetector.detectRoutes(bitmap)
                bitmap.recycle()
                res
            } else {
                emptyList()
            }
            if (!isActive) return@launch
            withContext(Dispatchers.Main) {
                _detectionState.value = DetectionUiState(
                    isScanning = false,
                    routeId = routeId,
                    candidates = candidates,
                    showPicker = true,
                    errorMessage = if (candidates.isEmpty()) {
                        "לא זוהו מסלולים צבעוניים מובהקים בתמונה. אפשר לסמן כל אחיזה (כולל שחור/לבן) בלחיצה ארוכה עם מטה הקסם."
                    } else null
                )
            }
        }
    }

    fun applyDetectedCandidate(routeId: String, candidate: DetectedRouteCandidate) {
        updateRouteById(routeId, immediateSave = true) { route ->
            route.copy(holds = candidate.holds)
        }
        dismissDetectionPicker()
    }

    fun dismissDetectionPicker() {
        scanJob?.cancel()
        _detectionState.value = DetectionUiState()
    }

    /**
     * Magic Wand segmentation on a photo: segments the real hold shape around (normX, normY).
     * Falls back to a manual template hold if the route has no photo or segmentation fails.
     */
    fun addHoldSmart(
        routeId: String,
        normX: Float,
        normY: Float,
        onResult: (Hold?) -> Unit
    ) {
        val route = _db.value.routes.firstOrNull { it.id == routeId }
        val nextStep = (route?.holds?.maxOfOrNull { it.stepOrder } ?: 0) + 1
        val imageUri = route?.imageUri

        if (imageUri == null) {
            val manual = addHold(routeId, normX, normY)
            onResult(manual)
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            val bitmap = repo.loadBitmapFromUriString(imageUri, maxEdgePx = 1024)
            val detected = if (bitmap != null) {
                val h = RouteDetector.detectHoldAtPoint(bitmap, normX, normY, nextStep)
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
                    // Do not drop a generic cartoon hold on top of a real photo if user tapped empty wall
                    onResult(null)
                }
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

    fun addHold(routeId: String, normX: Float, normY: Float): Hold {
        val route = _db.value.routes.firstOrNull { it.id == routeId }
        val nextStep = (route?.holds?.maxOfOrNull { it.stepOrder } ?: 0) + 1
        val defaultColor = route?.holds?.lastOrNull()?.colorHex ?: "#E74C3C"
        val newHold = Hold(
            id = "h_${UUID.randomUUID().toString().take(6)}",
            x = normX.coerceIn(0.04f, 0.96f),
            y = normY.coerceIn(0.04f, 0.96f),
            role = HoldRole.HAND,
            shape = HoldShape.JUG,
            colorHex = defaultColor,
            rotationDeg = 0f,
            scale = 1.0f,
            stepOrder = nextStep,
            note = ""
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

    fun resetDemoData() {
        val fresh = repo.createDefaultDatabase()
        _db.value = fresh
        _selectedRouteId.value = fresh.routes.firstOrNull()?.id
        scheduleSave(fresh, immediate = true)
    }

    fun exportJsonString(): String = repo.exportJson(_db.value)
}
