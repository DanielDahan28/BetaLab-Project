package com.betalab.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import com.betalab.app.model.BetaLabDatabase
import com.betalab.app.model.ClimberProfile
import com.betalab.app.model.ClimbingRoute
import com.betalab.app.model.Hold
import com.betalab.app.model.HoldRole
import com.betalab.app.model.HoldShape
import com.betalab.app.model.ImageEditParams
import com.betalab.app.model.RouteStatus
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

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

    fun parseJsonBackup(rawText: String): BetaLabDatabase? {
        return runCatching {
            json.decodeFromString<BetaLabDatabase>(rawText.trim())
        }.getOrNull()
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

    fun importImageNormalized(
        sourceUri: Uri,
        edit: ImageEditParams = ImageEditParams(),
        maxEdgePx: Int = 1800
    ): String? {
        return runCatching {
            // Decode slightly higher before cropping so a tight crop keeps crisp detail
            val decodeMax = if (edit.isDefault) maxEdgePx else 2400
            val oriented = loadBitmapFromUri(sourceUri, maxEdgePx = decodeMax)
                ?: return@runCatching copyMediaToInternal(sourceUri, "img", "jpg")

            // 1. User extra rotation (0/90/180/270)
            val rotDeg = ((edit.rotationDeg % 360) + 360) % 360
            val rotated = if (rotDeg != 0) {
                val m = Matrix().apply { postRotate(rotDeg.toFloat()) }
                val r = Bitmap.createBitmap(oriented, 0, 0, oriented.width, oriented.height, m, true)
                if (r !== oriented) oriented.recycle()
                r
            } else oriented

            // 2. Crop normalized rectangle
            val rw = rotated.width
            val rh = rotated.height
            val cx = (edit.left.coerceIn(0f, 0.9f) * rw).roundToInt().coerceIn(0, rw - 1)
            val cy = (edit.top.coerceIn(0f, 0.9f) * rh).roundToInt().coerceIn(0, rh - 1)
            val cw = ((edit.right.coerceIn(edit.left + 0.05f, 1f) - edit.left.coerceIn(0f, 0.9f)) * rw)
                .roundToInt().coerceIn(16, rw - cx)
            val ch = ((edit.bottom.coerceIn(edit.top + 0.05f, 1f) - edit.top.coerceIn(0f, 0.9f)) * rh)
                .roundToInt().coerceIn(16, rh - cy)

            val cropped = if (cx > 0 || cy > 0 || cw < rw || ch < rh) {
                val c = Bitmap.createBitmap(rotated, cx, cy, cw, ch)
                if (c !== rotated) rotated.recycle()
                c
            } else rotated

            // 3. Downscale if still larger than maxEdgePx
            val maxCur = max(cropped.width, cropped.height)
            val sized = if (maxCur > maxEdgePx) {
                val scale = maxEdgePx.toFloat() / maxCur.toFloat()
                val nw = (cropped.width * scale).roundToInt().coerceAtLeast(16)
                val nh = (cropped.height * scale).roundToInt().coerceAtLeast(16)
                val s = Bitmap.createScaledBitmap(cropped, nw, nh, true)
                if (s !== cropped) cropped.recycle()
                s
            } else cropped

            // 4. Optional brightness & contrast adjustment
            val finalBmp = if (abs(edit.brightness) >= 0.5f || abs(edit.contrast - 1f) >= 0.01f) {
                val outBmp = Bitmap.createBitmap(sized.width, sized.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(outBmp)
                val c = edit.contrast.coerceIn(0.7f, 1.5f)
                val t = (1f - c) * 128f + edit.brightness.coerceIn(-45f, 45f)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    colorFilter = ColorMatrixColorFilter(
                        ColorMatrix(
                            floatArrayOf(
                                c, 0f, 0f, 0f, t,
                                0f, c, 0f, 0f, t,
                                0f, 0f, c, 0f, t,
                                0f, 0f, 0f, 1f, 0f
                            )
                        )
                    )
                }
                canvas.drawBitmap(sized, 0f, 0f, paint)
                sized.recycle()
                outBmp
            } else sized

            val dir = File(context.filesDir, "media").apply { mkdirs() }
            val outFile = File(dir, "img_${UUID.randomUUID()}.jpg")
            FileOutputStream(outFile).use { out ->
                finalBmp.compress(Bitmap.CompressFormat.JPEG, 93, out)
            }
            finalBmp.recycle()
            Uri.fromFile(outFile).toString()
        }.getOrNull()
    }

    fun loadBitmapFromUri(uri: Uri, maxEdgePx: Int = 1400): Bitmap? {
        return loadBitmapFromUriString(uri.toString(), maxEdgePx = maxEdgePx)
    }

    fun loadBitmapFromUriString(uriStr: String, maxEdgePx: Int = 1600): Bitmap? {
        return runCatching {
            val uri = Uri.parse(uriStr)
            val orientation = context.contentResolver.openInputStream(uri)?.use { inp ->
                runCatching {
                    ExifInterface(inp).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { inp ->
                BitmapFactory.decodeStream(inp, null, bounds)
            }
            var sampleSize = 1
            val longest = max(bounds.outWidth, bounds.outHeight)
            if (longest > 0) {
                while (longest / (sampleSize * 2) >= maxEdgePx) {
                    sampleSize *= 2
                }
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val decoded = context.contentResolver.openInputStream(uri)?.use { inp ->
                BitmapFactory.decodeStream(inp, null, opts)
            } ?: return@runCatching null

            val oriented = applyExifOrientation(decoded, orientation)
            if (oriented !== decoded) decoded.recycle()
            oriented
        }.getOrNull()
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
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
                Hold("h3", 0.42f, 0.63f, HoldRole.START, HoldShape.JUG, "#E74C3C", -12f, 1.15f, 1, "התחלה בשתי ידיים"),
                Hold("h4", 0.68f, 0.52f, HoldRole.HAND, HoldShape.SLOPER, "#E74C3C", 22f, 1.25f, 2, "סלופר שטוח"),
                Hold("h5", 0.29f, 0.43f, HoldRole.HAND, HoldShape.PINCH, "#E74C3C", -28f, 1.1f, 3, "פינץ׳ חד"),
                Hold("h6", 0.56f, 0.31f, HoldRole.HAND, HoldShape.CRIMP, "#E74C3C", 5f, 1.0f, 4, "קרוקס — חצי קרימפ"),
                Hold("h7", 0.48f, 0.14f, HoldRole.FINISH, HoldShape.JUG, "#E74C3C", 0f, 1.3f, 5, "אחיזת סיום עמוקה")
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
                Hold("b1", 0.30f, 0.80f, HoldRole.FOOT, HoldShape.VOLUME, "#3B82F6", 15f, 1.35f, 1, "ווליום בסיס", isWallFeature = true),
                Hold("b2", 0.52f, 0.66f, HoldRole.START, HoldShape.SLOPER, "#3B82F6", -10f, 1.1f, 1, "איזון עדין"),
                Hold("b3", 0.68f, 0.46f, HoldRole.HAND, HoldShape.POCKET, "#3B82F6", 0f, 1.0f, 2, "פוקט שתי אצבעות"),
                Hold("b4", 0.40f, 0.34f, HoldRole.HAND, HoldShape.VOLUME, "#3B82F6", -18f, 1.4f, 3, "מנטל על הווליום", isWallFeature = true),
                Hold("b5", 0.46f, 0.15f, HoldRole.FINISH, HoldShape.JUG, "#3B82F6", 4f, 1.15f, 4, "סיום נקי")
            )
        )

        return BetaLabDatabase(
            profile = ClimberProfile(heightCm = 176, apeIndexCm = 2),
            routes = listOf(sampleRoute1, sampleRoute2)
        )
    }
}
