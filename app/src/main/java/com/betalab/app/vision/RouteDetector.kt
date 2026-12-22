package com.betalab.app.vision

import android.graphics.Bitmap
import android.graphics.Color
import com.betalab.app.model.DetectedRouteCandidate
import com.betalab.app.model.FullWallScanResult
import com.betalab.app.model.Hold
import com.betalab.app.model.HoldRole
import com.betalab.app.model.HoldShape
import com.betalab.app.model.NormPoint
import com.betalab.app.model.WallScaleEstimate
import java.util.ArrayDeque
import java.util.Locale
import java.util.UUID
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * On-device climbing computer vision engine (pure Kotlin):
 * 1. Multi-route color clustering (Red, Orange, Yellow, Green, Blue, Purple, Pink)
 * 2. Wall Features / Wooden Volumes detection (large neutral/wood/dark/geometric wall extensions)
 * 3. Flash / All-Holds mode (all holds on the wall + optional volumes for manual tap selection)
 * 4. Context-based Wall Scale calibration (crash pad detection + median hold size + route span)
 * 5. Magic Wand local segmentation (for individual holds and large wall volumes)
 */
object RouteDetector {

    private enum class ColorFamily(val labelHe: String, val fallbackHex: String) {
        RED("אדום", "#E74C3C"),
        ORANGE("כתום", "#F97316"),
        YELLOW("צהוב", "#FACC15"),
        GREEN("ירוק", "#22C55E"),
        BLUE("כחול", "#3B82F6"),
        PURPLE("סגול", "#A855F7"),
        PINK("ורוד", "#EC4899")
    }

    private data class ScaledImage(
        val width: Int,
        val height: Int,
        val pixels: IntArray
    )

    private fun prepareScaledImage(bitmap: Bitmap, maxDim: Int = 340): ScaledImage {
        val srcW = bitmap.width.coerceAtLeast(1)
        val srcH = bitmap.height.coerceAtLeast(1)
        val scale = min(1f, maxDim.toFloat() / max(srcW, srcH).toFloat())
        val w = (srcW * scale).roundToInt().coerceAtLeast(16)
        val h = (srcH * scale).roundToInt().coerceAtLeast(16)
        val scaled = if (w == srcW && h == srcH) {
            bitmap
        } else {
            Bitmap.createScaledBitmap(bitmap, w, h, true)
        }
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        if (scaled !== bitmap) {
            scaled.recycle()
        }
        return ScaledImage(w, h, pixels)
    }

    /**
     * Classifies vivid plastic holds while leaving natural wood/plywood/gray/black surfaces
     * unclassified so they can be handled by the wall-feature detector.
     */
    private fun classifyPixel(pixel: Int, hsv: FloatArray): ColorFamily? {
        val r = Color.red(pixel)
        val g = Color.green(pixel)
        val b = Color.blue(pixel)
        Color.RGBToHSV(r, g, b, hsv)
        val hue = hsv[0]
        val sat = hsv[1]
        val valB = hsv[2]

        if (valB < 0.16f || sat < 0.28f) return null

        return when {
            (hue < 13f || hue >= 342f) && sat >= 0.36f && valB >= 0.20f -> ColorFamily.RED
            // Higher saturation floor for orange/yellow keeps natural wooden volumes separate
            hue in 13f..36f && sat >= 0.55f && valB >= 0.34f -> ColorFamily.ORANGE
            hue in 36f..68f && sat >= 0.50f && valB >= 0.44f -> ColorFamily.YELLOW
            hue in 68f..164f && sat >= 0.30f && valB >= 0.18f -> ColorFamily.GREEN
            hue in 164f..255f && sat >= 0.32f && valB >= 0.18f -> ColorFamily.BLUE
            hue in 255f..305f && sat >= 0.28f && valB >= 0.18f -> ColorFamily.PURPLE
            hue in 305f..342f && sat >= 0.28f && valB >= 0.28f -> ColorFamily.PINK
            else -> null
        }
    }

    /**
     * Runs a complete wall scan: color-grouped routes + wall features/volumes + context scale calibration.
     */
    fun scanWallFull(bitmap: Bitmap): FullWallScanResult {
        val img = prepareScaledImage(bitmap, maxDim = 340)
        val matTopY = detectMatTopY(img)
        val routes = detectRoutesFromScaled(img, matTopY)
        val features = detectWallFeaturesFromScaled(img, matTopY)
        val allNonVolumeHolds = routes.flatMap { it.holds }.filterNot { it.isWallFeature || it.shape == HoldShape.VOLUME }
        val scaleEst = estimateWallScaleFromScaled(img, matTopY, allNonVolumeHolds, routeHolds = routes.firstOrNull()?.holds ?: emptyList())
        return FullWallScanResult(
            routes = routes,
            features = features,
            scaleEstimate = scaleEst
        )
    }

    /**
     * Standalone wall-feature (wooden/matte volumes) scan for on-demand feature addition.
     */
    fun detectWallFeatures(bitmap: Bitmap): List<Hold> {
        val img = prepareScaledImage(bitmap, maxDim = 340)
        val matTopY = detectMatTopY(img)
        return detectWallFeaturesFromScaled(img, matTopY)
    }

    /**
     * Flash / All-Holds mode: detects ALL holds on the wall across all colors,
     * plus high-contrast black/white holds and optional wall features, deduplicated.
     */
    fun detectAllHoldsOnWall(bitmap: Bitmap): Pair<List<Hold>, WallScaleEstimate> {
        val img = prepareScaledImage(bitmap, maxDim = 340)
        val matTopY = detectMatTopY(img)
        val routes = detectRoutesFromScaled(img, matTopY)
        val chromaticHolds = routes.flatMap { it.holds }
        val achromaticHolds = detectAchromaticHoldsFromScaled(img, matTopY, chromaticHolds)
        val features = detectWallFeaturesFromScaled(img, matTopY)

        val combined = mutableListOf<Hold>()
        combined.addAll(chromaticHolds)
        // Add non-overlapping black/white holds
        for (ah in achromaticHolds) {
            if (combined.none { hypot(it.x - ah.x, it.y - ah.y) < 0.035f }) {
                combined.add(ah)
            }
        }
        // Add non-overlapping wall features
        for (feat in features) {
            if (combined.none { it.isWallFeature && hypot(it.x - feat.x, it.y - feat.y) < 0.06f }) {
                combined.add(feat)
            }
        }

        val sorted = combined.sortedByDescending { it.y }.mapIndexed { i, h ->
            h.copy(stepOrder = i + 1)
        }
        val nonVolumes = sorted.filterNot { it.isWallFeature || it.shape == HoldShape.VOLUME }
        val scaleEst = estimateWallScaleFromScaled(img, matTopY, nonVolumes, routeHolds = emptyList())
        return sorted to scaleEst
    }

    /**
     * Context-based wall scale estimation from bitmap + current route holds.
     */
    fun estimateWallScale(bitmap: Bitmap?, routeHolds: List<Hold>): WallScaleEstimate {
        if (bitmap == null) {
            return estimateScaleFromHoldsOnly(routeHolds)
        }
        val img = prepareScaledImage(bitmap, maxDim = 300)
        val matTopY = detectMatTopY(img)
        val detectedRoutes = detectRoutesFromScaled(img, matTopY)
        val allHolds = (routeHolds + detectedRoutes.flatMap { it.holds })
            .filterNot { it.isWallFeature || it.shape == HoldShape.VOLUME }
        return estimateWallScaleFromScaled(img, matTopY, allHolds, routeHolds)
    }

    private fun estimateScaleFromHoldsOnly(holds: List<Hold>): WallScaleEstimate {
        val nonVol = holds.filterNot { it.isWallFeature || it.shape == HoldShape.VOLUME }
        if (nonVol.size >= 3) {
            val minY = nonVol.minOf { it.y }
            val maxY = nonVol.maxOf { it.y }
            val spanY = (maxY - minY).coerceAtLeast(0.18f)
            val est = (3.1f / spanY).coerceIn(2.4f, 6.2f)
            return WallScaleEstimate(
                estimatedHeightMeters = est,
                matTopY = null,
                clueSummaryHe = "פריסת אחיזות ← גובה תמונה ~${String.format(Locale.US, "%.1f", est)} מ׳"
            )
        }
        return WallScaleEstimate(
            estimatedHeightMeters = 4.2f,
            matTopY = null,
            clueSummaryHe = "ברירת מחדל (קיר ממוצע 4.2 מ׳)"
        )
    }

    /**
     * Detects the horizontal boundary of the gym crash pad in the bottom 32% of the photo.
     * Returns normalized Y coordinate (0..1) of the mat's top edge, or null if not clearly visible.
     */
    private fun detectMatTopY(img: ScaledImage): Float? {
        val w = img.width
        val h = img.height
        val startRow = (h * 0.68f).toInt().coerceIn(4, h - 10)
        val rowCount = h - startRow
        if (rowCount < 12) return null

        val meanR = FloatArray(rowCount)
        val meanG = FloatArray(rowCount)
        val meanB = FloatArray(rowCount)

        for (i in 0 until rowCount) {
            val y = startRow + i
            var sr = 0L; var sg = 0L; var sb = 0L
            val rowOff = y * w
            for (x in 0 until w) {
                val p = img.pixels[rowOff + x]
                sr += Color.red(p)
                sg += Color.green(p)
                sb += Color.blue(p)
            }
            meanR[i] = sr.toFloat() / w
            meanG[i] = sg.toFloat() / w
            meanB[i] = sb.toFloat() / w
        }

        var bestJump = 0f
        var bestRow = -1
        for (i in 4 until rowCount - 5) {
            var ar = 0f; var ag = 0f; var ab = 0f
            var br = 0f; var bg = 0f; var bb = 0f
            for (k in 1..4) {
                ar += meanR[i - k]; ag += meanG[i - k]; ab += meanB[i - k]
                br += meanR[i + k]; bg += meanG[i + k]; bb += meanB[i + k]
            }
            val dr = (ar - br) * 0.25f
            val dg = (ag - bg) * 0.25f
            val db = (ab - bb) * 0.25f
            val jump = sqrt(dr * dr + dg * dg + db * db)
            if (jump > bestJump) {
                bestJump = jump
                bestRow = startRow + i
            }
        }

        return if (bestJump >= 34f && bestRow in startRow until (h - 4)) {
            bestRow.toFloat() / h.toFloat()
        } else null
    }

    /**
     * Fuses context clues (crash pad line, median plastic hold diameter, route vertical span,
     * and standard 4.2m indoor bouldering wall height) to estimate real-world photo height in meters.
     */
    private fun estimateWallScaleFromScaled(
        img: ScaledImage,
        matTopY: Float?,
        allPlasticHolds: List<Hold>,
        routeHolds: List<Hold>
    ): WallScaleEstimate {
        var weightedSum = 0f
        var totalWeight = 0f
        val clues = mutableListOf<String>()

        // Clue 1: Crash pad line + standard 4.2m indoor bouldering wall height
        if (matTopY != null && matTopY in 0.68f..0.97f) {
            val wallSpanFrac = (matTopY - 0.02f).coerceIn(0.55f, 0.96f)
            val estFromMat = (4.2f / wallSpanFrac).coerceIn(3.4f, 6.2f)
            weightedSum += estFromMat * 0.45f
            totalWeight += 0.45f
            clues.add("מזרן (${(matTopY * 100).roundToInt()}%)")
        }

        // Clue 2: Median real-contour hold size (average bouldering hold diameter ~15cm = 0.15m)
        val diametersNormH = allPlasticHolds.mapNotNull { hold ->
            if (hold.contour.size < 3) return@mapNotNull null
            var minX = 1f; var maxX = 0f; var minY = 1f; var maxY = 0f
            for (pt in hold.contour) {
                if (pt.x < minX) minX = pt.x
                if (pt.x > maxX) maxX = pt.x
                if (pt.y < minY) minY = pt.y
                if (pt.y > maxY) maxY = pt.y
            }
            val wPx = (maxX - minX) * img.width
            val hPx = (maxY - minY) * img.height
            val equivDiamPx = sqrt((wPx * hPx).coerceAtLeast(1f)) * 0.85f
            val diamNormH = equivDiamPx / img.height.toFloat()
            if (diamNormH in 0.015f..0.14f) diamNormH else null
        }.sorted()

        if (diametersNormH.size >= 3) {
            val medianDiamH = diametersNormH[diametersNormH.size / 2]
            val estFromHolds = (0.15f / medianDiamH).coerceIn(2.1f, 6.8f)
            weightedSum += estFromHolds * 0.35f
            totalWeight += 0.35f
            clues.add("גודל אחיזות")
        }

        // Clue 3: Route vertical span (typical boulder spans ~3.1m vertically)
        val spanSource = if (routeHolds.size >= 3) routeHolds else allPlasticHolds
        if (spanSource.size >= 3) {
            val minY = spanSource.minOf { it.y }
            val maxY = spanSource.maxOf { it.y }
            val spanY = maxY - minY
            if (spanY in 0.25f..0.92f) {
                val estFromSpan = (3.1f / spanY).coerceIn(2.4f, 6.2f)
                weightedSum += estFromSpan * 0.20f
                totalWeight += 0.20f
                clues.add("גובה מסלול")
            }
        }

        val finalHeightM = if (totalWeight > 0f) {
            (weightedSum / totalWeight).coerceIn(2.2f, 6.8f)
        } else {
            clues.add("קיר ממוצע")
            4.2f
        }

        val summary = "${clues.joinToString(" + ")} → קיר ~${String.format(Locale.US, "%.1f", finalHeightM)} מ׳"
        return WallScaleEstimate(
            estimatedHeightMeters = finalHeightM,
            matTopY = matTopY,
            clueSummaryHe = summary
        )
    }

    private fun detectRoutesFromScaled(
        img: ScaledImage,
        matTopY: Float?
    ): List<DetectedRouteCandidate> {
        val w = img.width
        val h = img.height
        val totalPixels = w * h
        val hsv = FloatArray(3)
        val maxYPixel = if (matTopY != null) (matTopY * h).toInt().coerceIn(h / 2, h) else h

        val familyMasks = ColorFamily.entries.associateWith { BooleanArray(totalPixels) }
        val familyCounts = ColorFamily.entries.associateWith { 0 }.toMutableMap()

        for (y in 0 until maxYPixel) {
            val rowOff = y * w
            for (x in 0 until w) {
                val i = rowOff + x
                val fam = classifyPixel(img.pixels[i], hsv) ?: continue
                familyMasks[fam]!![i] = true
                familyCounts[fam] = (familyCounts[fam] ?: 0) + 1
            }
        }

        val minFamilyPixels = max(60, (totalPixels * 0.0018f).toInt())
        val minHoldArea = max(24, (totalPixels * 0.00038f).toInt())
        val maxHoldArea = (totalPixels * 0.14f).toInt()

        val candidates = mutableListOf<DetectedRouteCandidate>()

        for (family in ColorFamily.entries) {
            if ((familyCounts[family] ?: 0) < minFamilyPixels) continue
            val rawMask = familyMasks[family]!!
            val fallbackColorInt = Color.parseColor(family.fallbackHex)
            val closed = erode(dilate(rawMask, w, h, radius = 2), w, h, radius = 2)

            val components = extractComponents(
                mask = closed,
                rawMask = rawMask,
                pixels = img.pixels,
                w = w,
                h = h,
                minArea = minHoldArea,
                maxArea = maxHoldArea,
                fallbackColorInt = fallbackColorInt,
                contourEps = 1.2f
            )

            if (components.size < 2) continue

            val sortedComps = components
                .sortedByDescending { it.cy }
                .take(22)

            var sumR = 0L; var sumG = 0L; var sumB = 0L
            for (c in sortedComps) {
                sumR += c.avgR; sumG += c.avgG; sumB += c.avgB
            }
            val n = sortedComps.size.coerceAtLeast(1)
            val routeHex = rgbToHex((sumR / n).toInt(), (sumG / n).toInt(), (sumB / n).toInt())

            val holds = sortedComps.mapIndexed { idx, comp ->
                val role = when {
                    idx == sortedComps.lastIndex && sortedComps.size >= 3 -> HoldRole.FINISH
                    idx == 0 -> HoldRole.START
                    else -> HoldRole.HAND
                }
                val normArea = comp.area.toFloat() / totalPixels.toFloat()
                val shape = guessShapeFromBlob(comp.bboxW, comp.bboxH, normArea)
                Hold(
                    id = "auto_${family.name.lowercase(Locale.US)}_${idx + 1}_${UUID.randomUUID().toString().take(4)}",
                    x = (comp.cx / w.toFloat()).coerceIn(0.02f, 0.98f),
                    y = (comp.cy / h.toFloat()).coerceIn(0.02f, 0.98f),
                    role = role,
                    shape = shape,
                    colorHex = routeHex,
                    rotationDeg = 0f,
                    scale = 1.0f,
                    stepOrder = idx + 1,
                    note = "",
                    contour = comp.contour,
                    isWallFeature = false
                )
            }

            candidates.add(
                DetectedRouteCandidate(
                    id = "cand_${family.name.lowercase(Locale.US)}",
                    colorNameHe = family.labelHe,
                    colorHex = routeHex,
                    holds = holds
                )
            )
        }

        return candidates.sortedByDescending { it.holds.size }
    }

    /**
     * Estimates the dominant climbing-wall background RGB using medians of non-vivid pixels.
     */
    private fun estimateWallBackgroundRgb(img: ScaledImage, matTopY: Float?): Triple<Int, Int, Int> {
        val w = img.width
        val h = img.height
        val yStart = (h * 0.08f).toInt()
        val yEnd = ((matTopY ?: 0.88f) * h).toInt().coerceIn(yStart + 10, h)
        val xStart = (w * 0.08f).toInt()
        val xEnd = (w * 0.92f).toInt()
        val hsv = FloatArray(3)

        val rs = ArrayList<Int>(2048)
        val gs = ArrayList<Int>(2048)
        val bs = ArrayList<Int>(2048)

        var y = yStart
        while (y < yEnd) {
            val rowOff = y * w
            var x = xStart
            while (x < xEnd) {
                val p = img.pixels[rowOff + x]
                if (classifyPixel(p, hsv) == null) {
                    rs.add(Color.red(p))
                    gs.add(Color.green(p))
                    bs.add(Color.blue(p))
                }
                x += 2
            }
            y += 2
        }

        if (rs.isEmpty()) return Triple(160, 160, 160)
        rs.sort(); gs.sort(); bs.sort()
        val mid = rs.size / 2
        return Triple(rs[mid], gs[mid], bs[mid])
    }

    /**
     * Detects large wall features / wooden & matte volumes (פיצ'רים) that extend the climbing wall
     * and don't belong to a specific plastic hold color.
     */
    private fun detectWallFeaturesFromScaled(
        img: ScaledImage,
        matTopY: Float?
    ): List<Hold> {
        val w = img.width
        val h = img.height
        val totalPixels = w * h
        val maxYPixel = ((matTopY ?: 0.92f) * h).toInt().coerceIn(h / 2, h)
        val (bgR, bgG, bgB) = estimateWallBackgroundRgb(img, matTopY)
        val bgLuma = luma(bgR, bgG, bgB)
        val hsv = FloatArray(3)

        val rawMask = BooleanArray(totalPixels)
        for (y in 2 until maxYPixel - 2) {
            val rowOff = y * w
            for (x in 2 until w - 2) {
                val i = rowOff + x
                val p = img.pixels[i]
                // Skip vivid plastic holds
                if (classifyPixel(p, hsv) != null) continue
                val r = Color.red(p)
                val g = Color.green(p)
                val b = Color.blue(p)
                val dl = abs(luma(r, g, b) - bgLuma)
                val drgb = rgbDist(r, g, b, bgR, bgG, bgB)
                // Detects wooden/plywood volumes on gray walls, matte black/charcoal volumes, or bright volumes
                if (dl >= 30f || drgb >= 38f) {
                    rawMask[i] = true
                }
            }
        }

        // Stronger closing bridges screws, T-nuts, and plastic holds bolted ON TOP of a volume
        val closed = erode(dilate(rawMask, w, h, radius = 3), w, h, radius = 3)
        val minFeatArea = max(180, (totalPixels * 0.0085f).toInt())
        val maxFeatArea = (totalPixels * 0.24f).toInt()

        val comps = extractComponents(
            mask = closed,
            rawMask = rawMask,
            pixels = img.pixels,
            w = w,
            h = h,
            minArea = minFeatArea,
            maxArea = maxFeatArea,
            fallbackColorInt = Color.parseColor("#D97706"),
            contourEps = 2.3f, // Crisp polygonal contours for geometric volumes
            allowLargerWidth = true
        )

        return comps
            .filter { comp ->
                val fill = comp.area.toFloat() / (comp.bboxW * comp.bboxH).coerceAtLeast(1).toFloat()
                fill >= 0.26f
            }
            .sortedByDescending { it.area }
            .take(10)
            .sortedByDescending { it.cy }
            .mapIndexed { idx, comp ->
                Hold(
                    id = "feat_${idx + 1}_${UUID.randomUUID().toString().take(4)}",
                    x = (comp.cx / w.toFloat()).coerceIn(0.03f, 0.97f),
                    y = (comp.cy / h.toFloat()).coerceIn(0.03f, 0.97f),
                    role = HoldRole.HAND,
                    shape = HoldShape.VOLUME,
                    colorHex = "#D97706",
                    rotationDeg = 0f,
                    scale = 1.0f,
                    stepOrder = idx + 1,
                    note = "פיצ׳ר / ווליום קיר",
                    contour = comp.contour,
                    isWallFeature = true
                )
            }
    }

    /**
     * Detects smaller high-contrast dark (black) or bright (white) holds for Flash / All-Holds mode.
     */
    private fun detectAchromaticHoldsFromScaled(
        img: ScaledImage,
        matTopY: Float?,
        existingChromatic: List<Hold>
    ): List<Hold> {
        val w = img.width
        val h = img.height
        val totalPixels = w * h
        val maxYPixel = ((matTopY ?: 0.90f) * h).toInt().coerceIn(h / 2, h)
        val (bgR, bgG, bgB) = estimateWallBackgroundRgb(img, matTopY)
        val bgLuma = luma(bgR, bgG, bgB)
        val hsv = FloatArray(3)

        val darkMask = BooleanArray(totalPixels)
        val brightMask = BooleanArray(totalPixels)
        for (y in 2 until maxYPixel - 2) {
            val rowOff = y * w
            for (x in 2 until w - 2) {
                val i = rowOff + x
                val p = img.pixels[i]
                if (classifyPixel(p, hsv) != null) continue
                val l = luma(Color.red(p), Color.green(p), Color.blue(p))
                if (l < 52f && bgLuma - l > 45f) darkMask[i] = true
                if (l > 225f && l - bgLuma > 45f) brightMask[i] = true
            }
        }

        val minArea = max(24, (totalPixels * 0.00045f).toInt())
        val maxArea = (totalPixels * 0.0085f).toInt() // Smaller than wall features
        val results = mutableListOf<Hold>()

        for ((mask, hex, tag) in listOf(
            Triple(darkMask, "#334155", "dark"),
            Triple(brightMask, "#F8FAFC", "light")
        )) {
            val closed = erode(dilate(mask, w, h, 1), w, h, 1)
            val comps = extractComponents(
                mask = closed,
                rawMask = mask,
                pixels = img.pixels,
                w = w,
                h = h,
                minArea = minArea,
                maxArea = maxArea,
                fallbackColorInt = Color.parseColor(hex),
                contourEps = 1.2f
            )
            for (c in comps.take(18)) {
                val nx = (c.cx / w.toFloat()).coerceIn(0.02f, 0.98f)
                val ny = (c.cy / h.toFloat()).coerceIn(0.02f, 0.98f)
                if (existingChromatic.none { hypot(it.x - nx, it.y - ny) < 0.03f }) {
                    val normArea = c.area.toFloat() / totalPixels.toFloat()
                    results.add(
                        Hold(
                            id = "ach_${tag}_${UUID.randomUUID().toString().take(5)}",
                            x = nx,
                            y = ny,
                            role = HoldRole.HAND,
                            shape = guessShapeFromBlob(c.bboxW, c.bboxH, normArea),
                            colorHex = hex,
                            stepOrder = 1,
                            contour = c.contour,
                            isWallFeature = false
                        )
                    )
                }
            }
        }
        return results
    }

    /**
     * Magic Wand: segments a single hold (or large wall volume if featureMode = true)
     * at normalized tap coordinate (normX, normY).
     */
    fun detectHoldAtPoint(
        bitmap: Bitmap,
        normX: Float,
        normY: Float,
        nextStepOrder: Int,
        featureMode: Boolean = false
    ): Hold? {
        val img = prepareScaledImage(bitmap, maxDim = 360)
        val w = img.width
        val h = img.height
        val seedX = (normX * w).roundToInt().coerceIn(0, w - 1)
        val seedY = (normY * h).roundToInt().coerceIn(0, h - 1)

        var sr = 0L; var sg = 0L; var sb = 0L; var sc = 0
        for (dy in -1..1) {
            for (dx in -1..1) {
                val px = (seedX + dx).coerceIn(0, w - 1)
                val py = (seedY + dy).coerceIn(0, h - 1)
                val p = img.pixels[py * w + px]
                sr += Color.red(p); sg += Color.green(p); sb += Color.blue(p); sc++
            }
        }
        val seedR = (sr / sc).toInt()
        val seedG = (sg / sc).toInt()
        val seedB = (sb / sc).toInt()
        val seedHsv = FloatArray(3)
        Color.RGBToHSV(seedR, seedG, seedB, seedHsv)

        val radFraction = if (featureMode) 0.28f else 0.16f
        val maxRad = (min(w, h) * radFraction).roundToInt().coerceIn(22, if (featureMode) 105 else 62)
        val winMinX = (seedX - maxRad).coerceAtLeast(0)
        val winMaxX = (seedX + maxRad).coerceAtMost(w - 1)
        val winMinY = (seedY - maxRad).coerceAtLeast(0)
        val winMaxY = (seedY + maxRad).coerceAtMost(h - 1)
        val winW = winMaxX - winMinX + 1
        val winH = winMaxY - winMinY + 1

        val isChromatic = !featureMode && seedHsv[1] >= 0.24f && seedHsv[2] >= 0.16f

        val flood = runLocalFlood(
            img, winMinX, winMinY, winW, winH,
            seedX - winMinX, seedY - winMinY,
            seedR, seedG, seedB, seedHsv,
            isChromatic = isChromatic,
            tight = false,
            featureMode = featureMode
        ) ?: runLocalFlood(
            img, winMinX, winMinY, winW, winH,
            seedX - winMinX, seedY - winMinY,
            seedR, seedG, seedB, seedHsv,
            isChromatic = isChromatic,
            tight = true,
            featureMode = featureMode
        ) ?: return null

        val morphRad = if (featureMode) 2 else 1
        val smoothed = fillHoles(erode(dilate(flood.mask, winW, winH, morphRad), winW, winH, morphRad), winW, winH)
        val rawPts = traceOuterContour(smoothed, winW, winH)
        if (rawPts.size < 4) return null

        val simplified = rdpClosed(rawPts, eps = if (featureMode) 2.2f else 1.15f)
        val normContour = simplified.map { (lx, ly) ->
            NormPoint(
                x = ((winMinX + lx) / w.toFloat()).coerceIn(0.005f, 0.995f),
                y = ((winMinY + ly) / h.toFloat()).coerceIn(0.005f, 0.995f)
            )
        }

        val cx = ((winMinX + flood.meanLx) / w.toFloat()).coerceIn(0.02f, 0.98f)
        val cy = ((winMinY + flood.meanLy) / h.toFloat()).coerceIn(0.02f, 0.98f)
        val normArea = flood.area.toFloat() / (w * h).toFloat()
        val guessedShape = if (featureMode) HoldShape.VOLUME else guessShapeFromBlob(flood.bboxW, flood.bboxH, normArea)
        val hex = if (featureMode) "#D97706" else rgbToHex(seedR, seedG, seedB)

        return Hold(
            id = "${if (featureMode) "featwand" else "wand"}_${UUID.randomUUID().toString().take(6)}",
            x = cx,
            y = cy,
            role = HoldRole.HAND,
            shape = guessedShape,
            colorHex = hex,
            rotationDeg = 0f,
            scale = 1.0f,
            stepOrder = nextStepOrder,
            note = if (featureMode) "פיצ׳ר / ווליום קיר" else "",
            contour = normContour,
            isWallFeature = featureMode
        )
    }

    private data class FloodResult(
        val mask: BooleanArray,
        val area: Int,
        val meanLx: Float,
        val meanLy: Float,
        val bboxW: Int,
        val bboxH: Int
    )

    private fun runLocalFlood(
        img: ScaledImage,
        winMinX: Int,
        winMinY: Int,
        winW: Int,
        winH: Int,
        startLx: Int,
        startLy: Int,
        seedR: Int,
        seedG: Int,
        seedB: Int,
        seedHsv: FloatArray,
        isChromatic: Boolean,
        tight: Boolean,
        featureMode: Boolean
    ): FloodResult? {
        val winTotal = winW * winH
        val maxAllowed = (winTotal * if (featureMode) 0.58f else 0.48f).toInt()
        val localMask = BooleanArray(winTotal)
        val visited = BooleanArray(winTotal)
        val queue = ArrayDeque<Int>()
        val startIdx = startLy * winW + startLx
        visited[startIdx] = true
        localMask[startIdx] = true
        queue.add(startIdx)

        val tmpHsv = FloatArray(3)
        var area = 0
        var sumLx = 0L; var sumLy = 0L
        var minLx = winW; var maxLx = 0; var minLy = winH; var maxLy = 0
        var hitLeft = false; var hitRight = false; var hitTop = false; var hitBottom = false

        val hueTol = if (tight) 15f else 23f
        val satTol = if (tight) 0.28f else 0.40f
        val valTol = if (tight) 0.30f else 0.44f
        val rgbChromaticTol = if (tight) 36f else 54f
        val rgbAchromaticTol = when {
            featureMode && !tight -> 42f
            featureMode && tight -> 26f
            tight -> 24f
            else -> 38f
        }

        while (queue.isNotEmpty()) {
            val idx = queue.removeFirst()
            area++
            if (area > maxAllowed) return null
            val lx = idx % winW
            val ly = idx / winW
            sumLx += lx; sumLy += ly
            if (lx < minLx) minLx = lx
            if (lx > maxLx) maxLx = lx
            if (ly < minLy) minLy = ly
            if (ly > maxLy) maxLy = ly
            if (lx == 0) hitLeft = true
            if (lx == winW - 1) hitRight = true
            if (ly == 0) hitTop = true
            if (ly == winH - 1) hitBottom = true

            val neighbors = intArrayOf(
                if (lx + 1 < winW) idx + 1 else -1,
                if (lx - 1 >= 0) idx - 1 else -1,
                if (ly + 1 < winH) idx + winW else -1,
                if (ly - 1 >= 0) idx - winW else -1
            )
            for (ni in neighbors) {
                if (ni < 0 || visited[ni]) continue
                visited[ni] = true
                val gx = winMinX + (ni % winW)
                val gy = winMinY + (ni / winW)
                val p = img.pixels[gy * img.width + gx]
                val pr = Color.red(p); val pg = Color.green(p); val pb = Color.blue(p)

                val matches = if (isChromatic) {
                    Color.RGBToHSV(pr, pg, pb, tmpHsv)
                    val dHue = hueDistance(seedHsv[0], tmpHsv[0])
                    val dSat = abs(seedHsv[1] - tmpHsv[1])
                    val dVal = abs(seedHsv[2] - tmpHsv[2])
                    (dHue <= hueTol && dSat <= satTol && dVal <= valTol) ||
                        rgbDist(seedR, seedG, seedB, pr, pg, pb) <= rgbChromaticTol
                } else {
                    rgbDist(seedR, seedG, seedB, pr, pg, pb) <= rgbAchromaticTol
                }

                if (matches) {
                    localMask[ni] = true
                    queue.add(ni)
                }
            }
        }

        if (area < if (featureMode) 50 else 12) return null
        val bordersTouched = (if (hitLeft) 1 else 0) + (if (hitRight) 1 else 0) +
            (if (hitTop) 1 else 0) + (if (hitBottom) 1 else 0)
        if (bordersTouched >= 3) return null

        return FloodResult(
            mask = localMask,
            area = area,
            meanLx = sumLx.toFloat() / area.toFloat(),
            meanLy = sumLy.toFloat() / area.toFloat(),
            bboxW = maxLx - minLx + 1,
            bboxH = maxLy - minLy + 1
        )
    }

    private data class BlobComponent(
        val area: Int,
        val cx: Float,
        val cy: Float,
        val bboxW: Int,
        val bboxH: Int,
        val avgR: Int,
        val avgG: Int,
        val avgB: Int,
        val contour: List<NormPoint>
    )

    private fun extractComponents(
        mask: BooleanArray,
        rawMask: BooleanArray,
        pixels: IntArray,
        w: Int,
        h: Int,
        minArea: Int,
        maxArea: Int,
        fallbackColorInt: Int,
        contourEps: Float = 1.2f,
        allowLargerWidth: Boolean = false
    ): List<BlobComponent> {
        val visited = BooleanArray(w * h)
        val queue = ArrayDeque<Int>()
        val results = mutableListOf<BlobComponent>()
        val memberIndices = ArrayList<Int>(256)

        for (i in 0 until w * h) {
            if (!mask[i] || visited[i]) continue

            memberIndices.clear()
            visited[i] = true
            queue.add(i)

            var minX = w; var maxX = 0; var minY = h; var maxY = 0
            var sumX = 0L; var sumY = 0L
            var sumR = 0L; var sumG = 0L; var sumB = 0L
            var colorCount = 0

            while (queue.isNotEmpty()) {
                val curr = queue.removeFirst()
                memberIndices.add(curr)
                val x = curr % w
                val y = curr / w
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                sumX += x; sumY += y

                if (rawMask[curr]) {
                    val p = pixels[curr]
                    sumR += Color.red(p); sumG += Color.green(p); sumB += Color.blue(p)
                    colorCount++
                }

                if (x + 1 < w && mask[curr + 1] && !visited[curr + 1]) {
                    visited[curr + 1] = true; queue.add(curr + 1)
                }
                if (x - 1 >= 0 && mask[curr - 1] && !visited[curr - 1]) {
                    visited[curr - 1] = true; queue.add(curr - 1)
                }
                if (y + 1 < h && mask[curr + w] && !visited[curr + w]) {
                    visited[curr + w] = true; queue.add(curr + w)
                }
                if (y - 1 >= 0 && mask[curr - w] && !visited[curr - w]) {
                    visited[curr - w] = true; queue.add(curr - w)
                }
            }

            val area = memberIndices.size
            if (area < minArea || area > maxArea) continue

            val bw = maxX - minX + 1
            val bh = maxY - minY + 1

            val touchesBottom = maxY >= h - 3
            if (touchesBottom && bw > w * 0.42f) continue
            val maxDimFrac = if (allowLargerWidth) 0.62f else 0.55f
            if (bw > w * maxDimFrac || bh > h * maxDimFrac) continue

            val aspect = max(bw, bh).toFloat() / min(bw, bh).coerceAtLeast(1).toFloat()
            val fillRatio = area.toFloat() / (bw * bh).toFloat()
            if (aspect > 6.5f && fillRatio < 0.20f) continue

            val pad = 2
            val lw = bw + pad * 2
            val lh = bh + pad * 2
            val localGrid = BooleanArray(lw * lh)
            for (idx in memberIndices) {
                val lx = (idx % w) - minX + pad
                val ly = (idx / w) - minY + pad
                localGrid[ly * lw + lx] = true
            }
            val filled = dilate(fillHoles(localGrid, lw, lh), lw, lh, radius = 1)
            val rawContour = traceOuterContour(filled, lw, lh)
            if (rawContour.size < 4) continue

            val simplified = rdpClosed(rawContour, eps = contourEps)
            val normContour = simplified.map { (vx, vy) ->
                val gx = (minX - pad + vx).toFloat()
                val gy = (minY - pad + vy).toFloat()
                NormPoint(
                    x = (gx / w.toFloat()).coerceIn(0.002f, 0.998f),
                    y = (gy / h.toFloat()).coerceIn(0.002f, 0.998f)
                )
            }

            val avgR: Int; val avgG: Int; val avgB: Int
            if (colorCount > 0) {
                avgR = (sumR / colorCount).toInt().coerceIn(0, 255)
                avgG = (sumG / colorCount).toInt().coerceIn(0, 255)
                avgB = (sumB / colorCount).toInt().coerceIn(0, 255)
            } else {
                avgR = Color.red(fallbackColorInt)
                avgG = Color.green(fallbackColorInt)
                avgB = Color.blue(fallbackColorInt)
            }

            results.add(
                BlobComponent(
                    area = area,
                    cx = sumX.toFloat() / area.toFloat(),
                    cy = sumY.toFloat() / area.toFloat(),
                    bboxW = bw,
                    bboxH = bh,
                    avgR = avgR,
                    avgG = avgG,
                    avgB = avgB,
                    contour = normContour
                )
            )
        }
        return results
    }

    private fun dilate(src: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
        val out = BooleanArray(w * h)
        for (y in 0 until h) {
            val y0 = (y - radius).coerceAtLeast(0)
            val y1 = (y + radius).coerceAtMost(h - 1)
            for (x in 0 until w) {
                if (!src[y * w + x]) continue
                val x0 = (x - radius).coerceAtLeast(0)
                val x1 = (x + radius).coerceAtMost(w - 1)
                for (ny in y0..y1) {
                    val row = ny * w
                    for (nx in x0..x1) out[row + nx] = true
                }
            }
        }
        return out
    }

    private fun erode(src: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
        val out = BooleanArray(w * h)
        for (y in 0 until h) {
            val y0 = (y - radius).coerceAtLeast(0)
            val y1 = (y + radius).coerceAtMost(h - 1)
            for (x in 0 until w) {
                if (!src[y * w + x]) continue
                val x0 = (x - radius).coerceAtLeast(0)
                val x1 = (x + radius).coerceAtMost(w - 1)
                var allSet = true
                outer@ for (ny in y0..y1) {
                    val row = ny * w
                    for (nx in x0..x1) {
                        if (!src[row + nx]) { allSet = false; break@outer }
                    }
                }
                if (allSet) out[y * w + x] = true
            }
        }
        return out
    }

    private fun fillHoles(grid: BooleanArray, w: Int, h: Int): BooleanArray {
        val pw = w + 2; val ph = h + 2
        val ext = BooleanArray(pw * ph)
        for (y in 0 until h) {
            val srcRow = y * w; val dstRow = (y + 1) * pw + 1
            for (x in 0 until w) if (grid[srcRow + x]) ext[dstRow + x] = true
        }
        val visited = BooleanArray(pw * ph)
        val q = ArrayDeque<Int>()
        visited[0] = true; q.add(0)
        while (q.isNotEmpty()) {
            val idx = q.removeFirst()
            val cx = idx % pw; val cy = idx / pw
            if (cx + 1 < pw && !visited[idx + 1] && !ext[idx + 1]) { visited[idx + 1] = true; q.add(idx + 1) }
            if (cx - 1 >= 0 && !visited[idx - 1] && !ext[idx - 1]) { visited[idx - 1] = true; q.add(idx - 1) }
            if (cy + 1 < ph && !visited[idx + pw] && !ext[idx + pw]) { visited[idx + pw] = true; q.add(idx + pw) }
            if (cy - 1 >= 0 && !visited[idx - pw] && !ext[idx - pw]) { visited[idx - pw] = true; q.add(idx - pw) }
        }
        val out = BooleanArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) if (!visited[(y + 1) * pw + (x + 1)]) out[y * w + x] = true
        }
        return out
    }

    private fun traceOuterContour(grid: BooleanArray, w: Int, h: Int): List<Pair<Int, Int>> {
        fun isFilled(x: Int, y: Int): Boolean = x in 0 until w && y in 0 until h && grid[y * w + x]
        var startX = -1; var startY = -1
        outer@ for (y in 0 until h) {
            for (x in 0 until w) {
                if (isFilled(x, y)) { startX = x; startY = y; break@outer }
            }
        }
        if (startX < 0) return emptyList()

        val dx = intArrayOf(1, 0, -1, 0)
        val dy = intArrayOf(0, 1, 0, -1)
        var vx = startX; var vy = startY; var dir = 0
        val pts = ArrayList<Pair<Int, Int>>(64)
        pts.add(vx to vy)
        val maxSteps = (w + 1) * (h + 1) * 4

        for (step in 0 until maxSteps) {
            vx += dx[dir]; vy += dy[dir]
            if (vx == startX && vy == startY) break
            pts.add(vx to vy)
            val fl: Boolean; val fr: Boolean
            when (dir) {
                0 -> { fl = isFilled(vx, vy - 1); fr = isFilled(vx, vy) }
                1 -> { fl = isFilled(vx, vy); fr = isFilled(vx - 1, vy) }
                2 -> { fl = isFilled(vx - 1, vy); fr = isFilled(vx - 1, vy - 1) }
                else -> { fl = isFilled(vx - 1, vy - 1); fr = isFilled(vx, vy - 1) }
            }
            dir = when {
                fl -> (dir + 3) % 4
                fr -> dir
                else -> (dir + 1) % 4
            }
        }
        return pts
    }

    private fun rdpClosed(pts: List<Pair<Int, Int>>, eps: Float): List<Pair<Int, Int>> {
        if (pts.size <= 5) return pts
        val p0 = pts[0]
        var farIdx = 0; var maxDistSq = -1
        for (i in 1 until pts.size) {
            val ddx = pts[i].first - p0.first
            val ddy = pts[i].second - p0.second
            val dSq = ddx * ddx + ddy * ddy
            if (dSq > maxDistSq) { maxDistSq = dSq; farIdx = i }
        }
        if (farIdx == 0) return pts
        val half1 = rdpSegment(pts.subList(0, farIdx + 1), eps)
        val tail = ArrayList<Pair<Int, Int>>(pts.size - farIdx + 1)
        for (i in farIdx until pts.size) tail.add(pts[i])
        tail.add(pts[0])
        val half2 = rdpSegment(tail, eps)
        val merged = ArrayList<Pair<Int, Int>>(half1.size + half2.size)
        merged.addAll(half1.dropLast(1))
        merged.addAll(half2.dropLast(1))
        return if (merged.size >= 3) merged else pts
    }

    private fun rdpSegment(seg: List<Pair<Int, Int>>, eps: Float): List<Pair<Int, Int>> {
        if (seg.size <= 2) return seg
        val ax = seg.first().first.toFloat(); val ay = seg.first().second.toFloat()
        val bx = seg.last().first.toFloat(); val by = seg.last().second.toFloat()
        val abx = bx - ax; val aby = by - ay
        val denom = hypot(abx, aby)
        var maxD = -1f; var splitIdx = 0
        for (i in 1 until seg.lastIndex) {
            val px = seg[i].first.toFloat(); val py = seg[i].second.toFloat()
            val d = if (denom < 1e-4f) hypot(px - ax, py - ay) else abs(abx * (ay - py) - (ax - px) * aby) / denom
            if (d > maxD) { maxD = d; splitIdx = i }
        }
        return if (maxD > eps && splitIdx > 0) {
            val left = rdpSegment(seg.subList(0, splitIdx + 1), eps)
            val right = rdpSegment(seg.subList(splitIdx, seg.size), eps)
            left.dropLast(1) + right
        } else {
            listOf(seg.first(), seg.last())
        }
    }

    private fun guessShapeFromBlob(bw: Int, bh: Int, normArea: Float): HoldShape {
        val ratio = bw.toFloat() / bh.coerceAtLeast(1).toFloat()
        return when {
            normArea > 0.025f -> HoldShape.VOLUME
            normArea < 0.0014f -> HoldShape.FOOTHOLD
            ratio > 1.85f -> HoldShape.CRIMP
            ratio < 0.58f -> HoldShape.PINCH
            normArea > 0.0075f -> HoldShape.SLOPER
            else -> HoldShape.JUG
        }
    }

    private fun luma(r: Int, g: Int, b: Int): Float = 0.299f * r + 0.587f * g + 0.114f * b

    private fun hueDistance(h1: Float, h2: Float): Float {
        val d = abs(h1 - h2)
        return min(d, 360f - d)
    }

    private fun rgbDist(r1: Int, g1: Int, b1: Int, r2: Int, g2: Int, b2: Int): Float {
        val dr = (r1 - r2).toFloat(); val dg = (g1 - g2).toFloat(); val db = (b1 - b2).toFloat()
        return sqrt(dr * dr + dg * dg + db * db)
    }

    private fun rgbToHex(r: Int, g: Int, b: Int): String {
        return String.format(Locale.US, "#%02X%02X%02X", r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
    }
}
