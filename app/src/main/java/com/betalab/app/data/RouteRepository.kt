package com.betalab.app.data

import android.content.Context
import android.net.Uri
import com.betalab.app.model.BetaLabDatabase
import com.betalab.app.model.ClimberProfile
import com.betalab.app.model.ClimbingRoute
import com.betalab.app.model.Hold
import com.betalab.app.model.HoldRole
import com.betalab.app.model.HoldShape
import com.betalab.app.model.NormPoint
import com.betalab.app.model.PoseFrame
import com.betalab.app.model.RouteStatus
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

class RouteRepository(private val context: Context) {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val dbFile: File
        get() = File(context.filesDir, "betalab_database.json")

    fun loadDatabase(): BetaLabDatabase {
        if (!dbFile.exists()) {
            val initial = createDefaultDatabase()
            saveDatabase(initial)
            return initial
        }
        return runCatching {
            json.decodeFromString<BetaLabDatabase>(dbFile.readText())
        }.getOrElse {
            val fallback = createDefaultDatabase()
            saveDatabase(fallback)
            fallback
        }
    }

    @Synchronized
    fun saveDatabase(database: BetaLabDatabase) {
        runCatching {
            val tmpFile = File(context.filesDir, "betalab_database.json.tmp")
            tmpFile.writeText(json.encodeToString(database))
            if (!tmpFile.renameTo(dbFile)) {
                dbFile.writeText(tmpFile.readText())
                tmpFile.delete()
            }
        }
    }

    fun exportJson(database: BetaLabDatabase): String {
        return json.encodeToString(database)
    }

    fun copyMediaToInternal(sourceUri: Uri, prefix: String, ext: String): String? {
        return runCatching {
            val input = context.contentResolver.openInputStream(sourceUri) ?: return@runCatching null
            val dir = File(context.filesDir, "media").apply { mkdirs() }
            val outFile = File(dir, "${prefix}_${UUID.randomUUID()}.$ext")
            input.use { inp ->
                outFile.outputStream().use { output ->
                    inp.copyTo(output)
                }
            }
            Uri.fromFile(outFile).toString()
        }.getOrNull()
    }

    fun createDefaultDatabase(): BetaLabDatabase {
        val sampleRoute1 = ClimbingRoute(
            id = "route_1",
            name = "אדום אוברהאנג — פאנל B",
            location = "iClimb ראשון לציון",
            grade = "V5",
            wallAngleDeg = 30,
            date = "2026-12-20",
            status = RouteStatus.PROJECT,
            notes = "קרוקס בצעד 4: חייבים היל-הוק שמאלי על הסלופר לפני המשיכה לקרימפ הגבוה.",
            holds = listOf(
                Hold("h1", 0.34f, 0.84f, HoldRole.FOOT, HoldShape.FOOTHOLD, "#E74C3C", 10f, 0.9f, 1, "רגל שמאל התחלתית"),
                Hold("h2", 0.62f, 0.80f, HoldRole.FOOT, HoldShape.FOOTHOLD, "#E74C3C", -15f, 0.9f, 1, "רגל ימין דוחפת"),
                Hold("h3", 0.42f, 0.63f, HoldRole.START, HoldShape.JUG, "#E74C3C", -12f, 1.15f, 1, "התחלה בשתי ידיים — לשמור אגן צמוד לקיר"),
                Hold("h4", 0.68f, 0.52f, HoldRole.HAND, HoldShape.SLOPER, "#E74C3C", 22f, 1.25f, 2, "סלופר שטוח, למשוך בזווית נמוכה"),
                Hold("h5", 0.29f, 0.43f, HoldRole.HAND, HoldShape.PINCH, "#E74C3C", -28f, 1.1f, 3, "פינץ׳ חד עם אגודל למעלה"),
                Hold("h6", 0.56f, 0.31f, HoldRole.HAND, HoldShape.CRIMP, "#E74C3C", 5f, 1.0f, 4, "קרוקס! חצי קרימפ + דרופ-ני ימינה"),
                Hold("h7", 0.48f, 0.14f, HoldRole.FINISH, HoldShape.JUG, "#E74C3C", 0f, 1.3f, 5, "אחיזת סיום עמוקה — לייצב 3 שניות")
            ),
            poseFrames = listOf(
                PoseFrame(
                    id = "pf1",
                    label = "פתיחה (התחלה)",
                    hip = NormPoint(0.48f, 0.72f),
                    leftHand = NormPoint(0.39f, 0.63f),
                    rightHand = NormPoint(0.46f, 0.63f),
                    leftFoot = NormPoint(0.34f, 0.84f),
                    rightFoot = NormPoint(0.62f, 0.80f)
                ),
                PoseFrame(
                    id = "pf2",
                    label = "שליחה לסלופר ימין",
                    hip = NormPoint(0.52f, 0.64f),
                    leftHand = NormPoint(0.42f, 0.63f),
                    rightHand = NormPoint(0.68f, 0.52f),
                    leftFoot = NormPoint(0.34f, 0.84f),
                    rightFoot = NormPoint(0.62f, 0.80f)
                ),
                PoseFrame(
                    id = "pf3",
                    label = "קרוס לפינץ׳ שמאל",
                    hip = NormPoint(0.46f, 0.56f),
                    leftHand = NormPoint(0.29f, 0.43f),
                    rightHand = NormPoint(0.68f, 0.52f),
                    leftFoot = NormPoint(0.42f, 0.65f),
                    rightFoot = NormPoint(0.62f, 0.80f)
                ),
                PoseFrame(
                    id = "pf4",
                    label = "קרוקס — מתיחה לקרימפ",
                    hip = NormPoint(0.48f, 0.47f),
                    leftHand = NormPoint(0.29f, 0.43f),
                    rightHand = NormPoint(0.56f, 0.31f),
                    leftFoot = NormPoint(0.42f, 0.63f),
                    rightFoot = NormPoint(0.66f, 0.54f)
                ),
                PoseFrame(
                    id = "pf5",
                    label = "סיום (Top)",
                    hip = NormPoint(0.47f, 0.34f),
                    leftHand = NormPoint(0.45f, 0.14f),
                    rightHand = NormPoint(0.52f, 0.14f),
                    leftFoot = NormPoint(0.29f, 0.45f),
                    rightFoot = NormPoint(0.58f, 0.50f)
                )
            )
        )

        val sampleRoute2 = ClimbingRoute(
            id = "route_2",
            name = "כחול סלאב ווליומים",
            location = "iClimb תל אביב",
            grade = "V4",
            wallAngleDeg = -5,
            date = "2026-12-14",
            status = RouteStatus.SENT,
            notes = "עבודת רגליים איטית, משקל מעל כף רגל ימין לפני העלייה לווליום.",
            holds = listOf(
                Hold("b1", 0.30f, 0.80f, HoldRole.FOOT, HoldShape.VOLUME, "#3B82F6", 15f, 1.35f, 1, "ווליום בסיס"),
                Hold("b2", 0.52f, 0.66f, HoldRole.START, HoldShape.SLOPER, "#3B82F6", -10f, 1.1f, 1, "איזון עדין"),
                Hold("b3", 0.68f, 0.46f, HoldRole.HAND, HoldShape.POCKET, "#3B82F6", 0f, 1.0f, 2, "פוקט שתי אצבעות"),
                Hold("b4", 0.40f, 0.34f, HoldRole.HAND, HoldShape.VOLUME, "#3B82F6", -18f, 1.4f, 3, "ללחוץ מלמעלה (Mantle)"),
                Hold("b5", 0.46f, 0.15f, HoldRole.FINISH, HoldShape.JUG, "#3B82F6", 4f, 1.15f, 4, "סיום נקי")
            ),
            poseFrames = listOf(
                PoseFrame(
                    id = "bp1",
                    label = "עמידת פתיחה",
                    hip = NormPoint(0.44f, 0.72f),
                    leftHand = NormPoint(0.48f, 0.66f),
                    rightHand = NormPoint(0.55f, 0.66f),
                    leftFoot = NormPoint(0.30f, 0.80f),
                    rightFoot = NormPoint(0.56f, 0.84f)
                ),
                PoseFrame(
                    id = "bp2",
                    label = "מנטל על ווליום",
                    hip = NormPoint(0.45f, 0.50f),
                    leftHand = NormPoint(0.40f, 0.34f),
                    rightHand = NormPoint(0.68f, 0.46f),
                    leftFoot = NormPoint(0.30f, 0.76f),
                    rightFoot = NormPoint(0.52f, 0.66f)
                )
            )
        )

        return BetaLabDatabase(
            profile = ClimberProfile(heightCm = 176, apeIndexCm = 2),
            routes = listOf(sampleRoute1, sampleRoute2)
        )
    }
}
