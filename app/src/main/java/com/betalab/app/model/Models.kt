package com.betalab.app.model

import kotlinx.serialization.Serializable

@Serializable
enum class RouteStatus(val labelHe: String) {
    PROJECT("פרויקט"),
    SENT("נשלח"),
    FLASH("Flash")
}

@Serializable
enum class HoldRole(val labelHe: String) {
    START("התחלה"),
    HAND("יד"),
    FOOT("רגל"),
    FINISH("סיום")
}

@Serializable
enum class HoldShape(val labelHe: String) {
    JUG("ג׳אג"),
    CRIMP("קרימפ"),
    SLOPER("סלופר"),
    PINCH("פינץ׳"),
    POCKET("פוקט"),
    VOLUME("ווליום / פיצ׳ר"),
    FOOTHOLD("אחיזת רגל")
}

@Serializable
data class NormPoint(
    val x: Float,
    val y: Float
)

@Serializable
data class Hold(
    val id: String,
    val x: Float,              // Normalized centroid 0f..1f
    val y: Float,              // Normalized centroid 0f..1f
    val role: HoldRole = HoldRole.HAND,
    val shape: HoldShape = HoldShape.JUG,
    val colorHex: String = "#E74C3C",
    val rotationDeg: Float = 0f,
    val scale: Float = 1.0f,
    val stepOrder: Int = 1,
    val note: String = "",
    // Real pixel-segmented or manual-polygon outline in normalized 0f..1f coordinates
    val contour: List<NormPoint> = emptyList(),
    // True when this hold is a wall volume / feature
    val isWallFeature: Boolean = false,
    // Retro Flash transparent circular ring spotlight (normalized radius relative to min(W, H))
    val isRing: Boolean = false,
    val ringRadius: Float = 0.042f,
    // True for geometric volumes/manual polygons so edges stay razor-sharp straight lines
    val isSharpPolygon: Boolean = false
)

@Serializable
data class SavedWall(
    val id: String,
    val name: String,
    val location: String,
    val wallAngleDeg: Int = 15,
    val imageUri: String,
    val holds: List<Hold> = emptyList(),
    val createdDate: String = ""
)

data class DetectedRouteCandidate(
    val id: String,
    val colorNameHe: String,
    val colorHex: String,
    val holds: List<Hold>
)

data class ImageEditParams(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
    val rotationDeg: Int = 0,
    val brightness: Float = 0f,
    val contrast: Float = 1f
) {
    val isDefault: Boolean
        get() = left <= 0.005f &&
            top <= 0.005f &&
            right >= 0.995f &&
            bottom >= 0.995f &&
            ((rotationDeg % 360) == 0) &&
            kotlin.math.abs(brightness) < 0.5f &&
            kotlin.math.abs(contrast - 1f) < 0.01f
}

data class FullWallScanResult(
    val routes: List<DetectedRouteCandidate>,
    val features: List<Hold>
)

@Serializable
data class ClimbingRoute(
    val id: String,
    val name: String,
    val location: String,
    val grade: String,
    val wallAngleDeg: Int,
    val date: String,
    val status: RouteStatus = RouteStatus.PROJECT,
    val notes: String = "",
    val imageUri: String? = null,
    val videoUri: String? = null,
    val holds: List<Hold> = emptyList()
)

@Serializable
data class ClimberProfile(
    val heightCm: Int = 176,
    val apeIndexCm: Int = 2,
    // Null means auto-computed from hardest completed route; non-null is a manual override
    val manualClimbingGrade: String? = null
)

@Serializable
data class BetaLabDatabase(
    val profile: ClimberProfile = ClimberProfile(),
    val routes: List<ClimbingRoute> = emptyList(),
    val savedWalls: List<SavedWall> = emptyList()
)

val HoldColorPalette = listOf(
    "#E74C3C" to "אדום",
    "#3B82F6" to "כחול",
    "#22C55E" to "ירוק",
    "#FACC15" to "צהוב",
    "#A855F7" to "סגול",
    "#F97316" to "כתום",
    "#EC4899" to "ורוד",
    "#D97706" to "עץ / פיצ׳ר",
    "#F8FAFC" to "לבן",
    "#334155" to "שחור"
)

val GradeOptions = listOf(
    "V0", "V1", "V2", "V3", "V4", "V5", "V6", "V7", "V8", "V9", "V10", "V11", "V12"
)

fun parseGradeRank(grade: String): Int {
    val cleaned = grade.trim().uppercase()
    if (cleaned.startsWith("V")) {
        return cleaned.drop(1).takeWhile { it.isDigit() }.toIntOrNull() ?: -1
    }
    return -1
}
