package com.betalab.app.vision

import android.graphics.Bitmap
import android.graphics.Color
import com.betalab.app.model.DetectedRouteCandidate
import com.betalab.app.model.FullWallScanResult
import com.betalab.app.model.Hold
import com.betalab.app.model.HoldRole
import com.betalab.app.model.HoldShape
import com.betalab.app.model.NormPoint
import java.util.ArrayDeque
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * High-resolution on-device climbing CV engine (v1.8):
 * 1. Active-ROI detection strips black/white letterbox bars before background calculations
 * 2. Strict Chroma + HSV two-tier classification prevents cool-shadowed black/charcoal volumes
 *    from leaking into BLUE plastic or getting erased by inpainting
 * 3. Per-Hold Dominant Hue check + Route Color Coherence Filter eliminates cross-color bleed
 *    between neighboring routes (e.g. pink vs red vs orange)
 * 4. Rebuilt Wall Features (Volumes) detector:
 *    - Inpaints ONLY genuinely vivid plastic holds (chroma >= 52, sat >= 0.38)
 *    - Dark-Excluded O(1) Integral-Image local wall reference so large dark pyramids/triangles
 *      keep massive contrast even in their center and on shaded overhangs
 *    - Disables bright-volume mask on light/gray walls (prevents false white-wall blobs)
 *    - Tighter morphological closing (radius=2) + Convex-Hull solidity >= 0.50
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

    private data class ActiveRoi(
        val left: Int,
        val top: Int,
        val right: Int,   // inclusive
        val bottom: Int   // inclusive
    ) {
        val width: Int get() = (right - left + 1).coerceAtLeast(1)
        val height: Int get() = (bottom - top + 1).coerceAtLeast(1)
        val area: Int get() = width * height
    }

    private data class PixelClass(
        val family: ColorFamily,
        val isStrong: Boolean
    )

    private fun prepareScaledImage(bitmap: Bitmap, maxDim: Int = 720): ScaledImage {
        val srcW = bitmap.width.coerceAtLeast(1)
        val srcH = bitmap.height.coerceAtLeast(1)
        val scale = min(1f, maxDim.toFloat() / max(srcW, srcH).toFloat())
        val w = (srcW * scale).roundToInt().coerceAtLeast(32)
        val h = (srcH * scale).roundToInt().coerceAtLeast(32)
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

    private fun detectActiveRoi(img: ScaledImage): ActiveRoi {
        val w = img.width
        val h = img.height
        val luma = FloatArray(w * h) { i ->
            val p = img.pixels[i]
            luma(Color.red(p), Color.green(p), Color.blue(p))
        }

        fun isActiveRow(y: Int): Boolean {
            val rowOff = y * w
            var sum = 0.0; var sumSq = 0.0
            for (x in 0 until w) {
                val v = luma[rowOff + x].toDouble()
                sum += v; sumSq += v * v
            }
            val mean = sum / w
            val std = sqrt(max(0.0, sumSq / w - mean * mean))
            val isBlackBar = mean < 15.0 && std < 12.0
            val isWhiteBar = mean > 243.0 && std < 10.0
            return !isBlackBar && !isWhiteBar
        }

        fun isActiveCol(x: Int, y0: Int, y1: Int): Boolean {
            val count = (y1 - y0 + 1).coerceAtLeast(1)
            var sum = 0.0; var sumSq = 0.0
            for (y in y0..y1) {
                val v = luma[y * w + x].toDouble()
                sum += v; sumSq += v * v
            }
            val mean = sum / count
            val std = sqrt(max(0.0, sumSq / count - mean * mean))
            val isBlackBar = mean < 15.0 && std < 12.0
            val isWhiteBar = mean > 243.0 && std < 10.0
            return !isBlackBar && !isWhiteBar
        }

        var top = 0
        while (top < h - 16 && !isActiveRow(top)) top++
        var bottom = h - 1
        while (bottom > top + 16 && !isActiveRow(bottom)) bottom--

        var left = 0
        while (left < w - 16 && !isActiveCol(left, top, bottom)) left++
        var right = w - 1
        while (right > left + 16 && !isActiveCol(right, top, bottom)) right--

        return ActiveRoi(left, top, right, bottom)
    }

    /**
     * Chroma-protected two-tier HSV classification:
     * Dark shadows and cool-tinted charcoal volumes (e.g. RGB(44, 59, 80) with chroma=36)
     * have high HSV saturation but LOW chroma -> strictly rejected from strong blue/purple/green!
     */
    private fun classifyPixelTier(pixel: Int, hsv: FloatArray): PixelClass? {
        val r = Color.red(pixel)
        val g = Color.green(pixel)
        val b = Color.blue(pixel)
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val chroma = maxC - minC

        Color.RGBToHSV(r, g, b, hsv)
        val hue = hsv[0]
        val sat = hsv[1]
        val valB = hsv[2]

        if (valB < 0.16f || sat < 0.16f || chroma < 24) return null

        // Strong plastic hold must have genuine chroma (higher threshold in dark/cool shadows!)
        val strongChromaFloor = if (valB < 0.44f) 46 else 38
        val chalkBoost = if (valB >= 0.56f && chroma >= 28) 0.05f else 0f

        return when {
            hue < 11f || hue >= 344f -> when {
                sat >= 0.36f && valB >= 0.22f && chroma >= strongChromaFloor -> PixelClass(ColorFamily.RED, true)
                sat >= (0.21f - chalkBoost) && valB >= 0.20f && chroma >= 26 -> PixelClass(ColorFamily.RED, false)
                else -> null
            }
            hue in 11f..37f -> when {
                // Keep natural wooden volumes out of orange strong tier
                sat >= 0.54f && valB >= 0.35f && chroma >= 52 -> PixelClass(ColorFamily.ORANGE, true)
                sat >= (0.36f - chalkBoost) && valB >= 0.34f && chroma >= 36 -> PixelClass(ColorFamily.ORANGE, false)
                else -> null
            }
            hue in 37f..68f -> when {
                sat >= 0.46f && valB >= 0.42f && chroma >= 48 -> PixelClass(ColorFamily.YELLOW, true)
                sat >= (0.30f - chalkBoost) && valB >= 0.40f && chroma >= 34 -> PixelClass(ColorFamily.YELLOW, false)
                else -> null
            }
            hue in 68f..166f -> when {
                sat >= 0.30f && valB >= 0.20f && chroma >= strongChromaFloor -> PixelClass(ColorFamily.GREEN, true)
                sat >= (0.19f - chalkBoost) && valB >= 0.18f && chroma >= 26 -> PixelClass(ColorFamily.GREEN, false)
                else -> null
            }
            hue in 166f..254f -> when {
                // Higher chroma floor prevents dark blue-gray charcoal volumes from leaking into BLUE!
                sat >= 0.34f && valB >= 0.24f && chroma >= max(48, strongChromaFloor) -> PixelClass(ColorFamily.BLUE, true)
                sat >= (0.22f - chalkBoost) && valB >= 0.22f && chroma >= 32 -> PixelClass(ColorFamily.BLUE, false)
                else -> null
            }
            hue in 254f..304f -> when {
                sat >= 0.30f && valB >= 0.22f && chroma >= max(46, strongChromaFloor) -> PixelClass(ColorFamily.PURPLE, true)
                sat >= (0.20f - chalkBoost) && valB >= 0.20f && chroma >= 30 -> PixelClass(ColorFamily.PURPLE, false)
                else -> null
            }
            hue in 304f..344f -> when {
                sat >= 0.30f && valB >= 0.30f && chroma >= 44 -> PixelClass(ColorFamily.PINK, true)
                sat >= (0.19f - chalkBoost) && valB >= 0.26f && chroma >= 28 -> PixelClass(ColorFamily.PINK, false)
                else -> null
            }
            else -> null
        }
    }

    /**
     * Checks whether a hold's true dominant HSV (computed from its core pixels) genuinely belongs
     * to the target color family — prevents cross-color bleeding (e.g. pink edge pixels leaking into red/orange).
     */
    private fun doesDominantHueMatchFamily(hue: Float, sat: Float, valB: Float, family: ColorFamily): Boolean {
        return when (family) {
            ColorFamily.RED -> (hue < 12.5f || hue >= 342f) && sat >= 0.28f
            ColorFamily.ORANGE -> hue in 10.5f..39f && sat >= 0.42f && valB >= 0.32f
            ColorFamily.YELLOW -> hue in 36f..70f && sat >= 0.36f && valB >= 0.38f
            ColorFamily.GREEN -> hue in 66f..168f && sat >= 0.24f
            ColorFamily.BLUE -> hue in 165f..256f && sat >= 0.28f
            ColorFamily.PURPLE -> hue in 252f..306f && sat >= 0.24f
            ColorFamily.PINK -> hue in 302f..346f && sat >= 0.24f && valB >= 0.26f
        }
    }

    /**
     * Circular mean hue (0..360) for a list of hold components.
     */
    private fun circularMeanHue(comps: List<BlobComponent>): Float {
        if (comps.isEmpty()) return 0f
        var sx = 0.0; var sy = 0.0
        for (c in comps) {
            val rad = c.domHue * PI / 180.0
            sx += cos(rad); sy += sin(rad)
        }
        val ang = atan2(sy, sx) * 180.0 / PI
        return ((ang + 360.0) % 360.0).toFloat()
    }

    /**
     * Route Color Coherence Filter: drops outlier holds whose dominant hue or color profile
     * does not match the consensus color of the route (eliminates stray pink/orange/red bleed).
     */
    private fun filterRouteColorCoherence(
        cluster: List<BlobComponent>,
        family: ColorFamily
    ): List<BlobComponent> {
        if (cluster.size < 3) return cluster
        // Compute consensus hue (weighted toward larger/clearer holds)
        val sortedByArea = cluster.sortedByDescending { it.area }
        val corePool = sortedByArea.take(max(3, (cluster.size * 0.7f).roundToInt()))
        val meanHue = circularMeanHue(corePool)
        val medVal = corePool.map { it.domVal }.sorted()[corePool.size / 2]

        // Tighter hue window for densely packed warm colors (Red/Orange/Yellow/Pink)
        val maxHueDev = when (family) {
            ColorFamily.RED, ColorFamily.ORANGE, ColorFamily.YELLOW, ColorFamily.PINK -> 16.5f
            ColorFamily.GREEN, ColorFamily.BLUE, ColorFamily.PURPLE -> 26f
        }

        val filtered = cluster.filter { c ->
            val dHue = hueDistance(c.domHue, meanHue)
            val dVal = abs(c.domVal - medVal)
            dHue <= maxHueDev && dVal <= 0.42f
        }
        return if (filtered.size >= 2) filtered else cluster
    }

    /**
     * Full scan: spatially & linearly separated color routes (with color coherence) + precision volume features.
     */
    fun scanWallFull(bitmap: Bitmap): FullWallScanResult {
        val img = prepareScaledImage(bitmap, maxDim = 720)
        val roi = detectActiveRoi(img)
        val matTopY = detectMatTopY(img, roi)
        val routes = detectRoutesFromScaled(img, roi, matTopY)
        val featImg = prepareScaledImage(bitmap, maxDim = 340)
        val featRoi = detectActiveRoi(featImg)
        val features = detectWallFeaturesFromScaled(featImg, featRoi, matTopY)
        return FullWallScanResult(routes = routes, features = features)
    }

    /**
     * Standalone wall-feature (volumes) scan.
     */
    fun detectWallFeatures(bitmap: Bitmap): List<Hold> {
        val img = prepareScaledImage(bitmap, maxDim = 340)
        val roi = detectActiveRoi(img)
        val matTopY = detectMatTopY(img, roi)
        return detectWallFeaturesFromScaled(img, roi, matTopY)
    }

    /**
     * Opt-in Flash mode: detects ALL holds on the wall (chromatic + achromatic + volumes).
     */
    fun detectAllHoldsOnWall(bitmap: Bitmap): List<Hold> {
        val img = prepareScaledImage(bitmap, maxDim = 720)
        val roi = detectActiveRoi(img)
        val matTopY = detectMatTopY(img, roi)

        val chromaticHolds = extractAllChromaticHolds(img, roi, matTopY)
        val achromaticHolds = detectAchromaticHoldsFromScaled(img, roi, matTopY, chromaticHolds)
        val featImg = prepareScaledImage(bitmap, maxDim = 340)
        val featRoi = detectActiveRoi(featImg)
        val features = detectWallFeaturesFromScaled(featImg, featRoi, matTopY)

        val combined = mutableListOf<Hold>()
        combined.addAll(chromaticHolds)
        for (ah in achromaticHolds) {
            if (combined.none { hypot(it.x - ah.x, it.y - ah.y) < 0.020f }) {
                combined.add(ah)
            }
        }
        for (feat in features) {
            if (combined.none { it.isWallFeature && hypot(it.x - feat.x, it.y - feat.y) < 0.055f }) {
                combined.add(feat)
            }
        }

        return combined.sortedByDescending { it.y }.mapIndexed { i, h ->
            h.copy(stepOrder = i + 1)
        }
    }

    private fun detectMatTopY(img: ScaledImage, roi: ActiveRoi): Float? {
        val w = img.width
        val h = img.height
        val startRow = (roi.top + (roi.height * 0.72f).toInt()).coerceIn(roi.top + 4, (roi.bottom - 10).coerceAtLeast(roi.top + 4))
        val rowCount = roi.bottom - startRow + 1
        if (rowCount < 14) return null

        val meanR = FloatArray(rowCount)
        val meanG = FloatArray(rowCount)
        val meanB = FloatArray(rowCount)

        for (i in 0 until rowCount) {
            val y = startRow + i
            var sr = 0L; var sg = 0L; var sb = 0L
            val rowOff = y * w
            for (x in roi.left..roi.right) {
                val p = img.pixels[rowOff + x]
                sr += Color.red(p); sg += Color.green(p); sb += Color.blue(p)
            }
            val cnt = roi.width.toFloat()
            meanR[i] = sr / cnt; meanG[i] = sg / cnt; meanB[i] = sb / cnt
        }

        val win = max(3, (roi.height * 0.012f).toInt())
        var bestJump = 0f
        var bestRow = -1
        for (i in win until rowCount - win - 1) {
            var ar = 0f; var ag = 0f; var ab = 0f
            var br = 0f; var bg = 0f; var bb = 0f
            for (k in 1..win) {
                ar += meanR[i - k]; ag += meanG[i - k]; ab += meanB[i - k]
                br += meanR[i + k]; bg += meanG[i + k]; bb += meanB[i + k]
            }
            val inv = 1f / win
            val dr = (ar - br) * inv; val dg = (ag - bg) * inv; val db = (ab - bb) * inv
            val jump = sqrt(dr * dr + dg * dg + db * db)
            if (jump > bestJump) {
                bestJump = jump
                bestRow = startRow + i
            }
        }

        return if (bestJump >= 38f && bestRow in startRow until (roi.bottom - 3)) {
            bestRow.toFloat() / h.toFloat()
        } else null
    }

    private fun detectRoutesFromScaled(
        img: ScaledImage,
        roi: ActiveRoi,
        matTopY: Float?
    ): List<DetectedRouteCandidate> {
        val w = img.width
        val h = img.height
        val totalPixels = w * h
        val maxYPixel = if (matTopY != null) {
            ((matTopY - 0.008f) * h).toInt().coerceIn(roi.top + roi.height / 2, roi.bottom + 1)
        } else {
            roi.bottom + 1
        }
        val hsv = FloatArray(3)

        val weakMasks = ColorFamily.entries.associateWith { BooleanArray(totalPixels) }
        val strongMasks = ColorFamily.entries.associateWith { BooleanArray(totalPixels) }
        val strongCounts = ColorFamily.entries.associateWith { 0 }.toMutableMap()

        for (y in roi.top until maxYPixel) {
            val rowOff = y * w
            for (x in roi.left..roi.right) {
                val i = rowOff + x
                val cls = classifyPixelTier(img.pixels[i], hsv) ?: continue
                weakMasks[cls.family]!![i] = true
                if (cls.isStrong) {
                    strongMasks[cls.family]!![i] = true
                    strongCounts[cls.family] = (strongCounts[cls.family] ?: 0) + 1
                }
            }
        }

        val minFamilyStrongPixels = max(24, (roi.area * 0.00016f).toInt())
        val minHoldArea = max(11, (roi.area * 0.000032f).toInt())
        val maxHoldArea = (roi.area * 0.075f).toInt()
        val closeRadius = if (max(roi.width, roi.height) >= 480) 2 else 1

        val allCandidates = mutableListOf<DetectedRouteCandidate>()

        for (family in ColorFamily.entries) {
            if ((strongCounts[family] ?: 0) < minFamilyStrongPixels) continue
            val weak = weakMasks[family]!!
            val strong = strongMasks[family]!!
            val fallbackColorInt = Color.parseColor(family.fallbackHex)

            val closed = erodeSep(dilateSep(weak, w, h, closeRadius), w, h, closeRadius)
            val rawComps = extractComponents(
                mask = closed,
                strongMask = strong,
                pixels = img.pixels,
                w = w,
                h = h,
                roi = roi,
                maxYPixel = maxYPixel,
                minArea = minHoldArea,
                maxArea = maxHoldArea,
                fallbackColorInt = fallbackColorInt,
                contourEps = 1.6f,
                smoothInflate = true,
                strictBorderFilter = true,
                requireStrongCore = true
            )

            // Per-hold dominant hue verification eliminates cross-family edge leaks!
            val comps = rawComps.filter { c ->
                doesDominantHueMatchFamily(c.domHue, c.domSat, c.domVal, family)
            }
            if (comps.size < 2) continue

            val spatialGroups = splitIntoSpatialClusters(comps, roi.height)
            val routeClusters = spatialGroups
                .flatMap { group -> splitClusterIntoLinearRoutes(group, roi.height, depth = 0) }
                .map { cluster -> filterRouteColorCoherence(cluster, family) }
                .filter { it.size >= 2 }
                .sortedBy { cluster -> cluster.map { it.cx }.average() }

            if (routeClusters.isEmpty()) continue

            routeClusters.forEachIndexed { clusterIdx, cluster ->
                val sortedComps = cluster.sortedByDescending { it.cy }.take(36)

                var sumR = 0L; var sumG = 0L; var sumB = 0L
                for (c in sortedComps) {
                    sumR += c.avgR; sumG += c.avgG; sumB += c.avgB
                }
                val n = sortedComps.size.coerceAtLeast(1)
                val routeHex = rgbToHex((sumR / n).toInt(), (sumG / n).toInt(), (sumB / n).toInt())

                val labelHe = when (routeClusters.size) {
                    1 -> family.labelHe
                    2 -> if (clusterIdx == 0) "${family.labelHe} (שמאל)" else "${family.labelHe} (ימין)"
                    3 -> when (clusterIdx) {
                        0 -> "${family.labelHe} (שמאל)"
                        1 -> "${family.labelHe} (מרכז)"
                        else -> "${family.labelHe} (ימין)"
                    }
                    else -> "${family.labelHe} ${clusterIdx + 1}"
                }

                val holds = sortedComps.mapIndexed { idx, comp ->
                    val role = when {
                        idx == sortedComps.lastIndex && sortedComps.size >= 3 -> HoldRole.FINISH
                        idx == 0 -> HoldRole.START
                        else -> HoldRole.HAND
                    }
                    val normArea = comp.area.toFloat() / roi.area.toFloat()
                    val shape = guessShapeFromBlob(comp.bboxW, comp.bboxH, normArea)
                    Hold(
                        id = "auto_${family.name.lowercase(Locale.US)}_${clusterIdx}_${idx + 1}_${UUID.randomUUID().toString().take(4)}",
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
                        isWallFeature = false,
                        isSharpPolygon = false
                    )
                }

                allCandidates.add(
                    DetectedRouteCandidate(
                        id = "cand_${family.name.lowercase(Locale.US)}_$clusterIdx",
                        colorNameHe = labelHe,
                        colorHex = routeHex,
                        holds = holds
                    )
                )
            }
        }

        return allCandidates.sortedByDescending { it.holds.size }
    }

    private fun splitIntoSpatialClusters(
        comps: List<BlobComponent>,
        roiH: Int
    ): List<List<BlobComponent>> {
        val n = comps.size
        if (n <= 1) return listOf(comps)

        val visited = BooleanArray(n)
        val clusters = mutableListOf<List<BlobComponent>>()
        val q = ArrayDeque<Int>()
        val invH = 1f / roiH.coerceAtLeast(1).toFloat()

        val maxDxH = 0.16f
        val maxDyH = 0.27f

        for (i in 0 until n) {
            if (visited[i]) continue
            visited[i] = true
            q.add(i)
            val cluster = mutableListOf<BlobComponent>()
            while (q.isNotEmpty()) {
                val u = q.removeFirst()
                val cu = comps[u]
                cluster.add(cu)
                for (v in 0 until n) {
                    if (visited[v]) continue
                    val cv = comps[v]
                    val dxH = abs(cu.cx - cv.cx) * invH
                    val dyH = abs(cu.cy - cv.cy) * invH
                    if (hypot(dxH / maxDxH, dyH / maxDyH) <= 1.0f) {
                        visited[v] = true
                        q.add(v)
                    }
                }
            }
            clusters.add(cluster)
        }
        return clusters
    }

    private data class TrackPoint(val xh: Float, val yh: Float, val comp: BlobComponent)

    private fun fitXOfY(pts: List<TrackPoint>): Pair<Float, Float> {
        val n = pts.size
        if (n == 0) return 0f to 0.5f
        var sumX = 0f; var sumY = 0f
        for (p in pts) { sumX += p.xh; sumY += p.yh }
        val mx = sumX / n; val my = sumY / n
        var num = 0f; var den = 0f
        for (p in pts) {
            val dy = p.yh - my
            num += dy * (p.xh - mx)
            den += dy * dy
        }
        val reg = if (n <= 3) 0.035f else 0.012f
        val a = (num / (den + reg)).coerceIn(-1.15f, 1.15f)
        return a to (mx - a * my)
    }

    private fun trackCost(pts: List<TrackPoint>): Float {
        val n = pts.size
        if (n == 0) return 1f
        if (n == 1) return 0.09f
        val (a, b) = fitXOfY(pts)
        var sqErr = 0f
        for (p in pts) { val err = p.xh - (a * p.yh + b); sqErr += err * err }
        val rms = if (n > 2) sqrt(sqErr / (n - 1).toFloat()) else sqrt(sqErr / n.toFloat()) + 0.025f
        val ordered = pts.sortedByDescending { it.yh }
        var maxJump = 0f
        for (i in 0 until ordered.lastIndex) {
            val j = hypot(ordered[i + 1].xh - ordered[i].xh, ordered[i + 1].yh - ordered[i].yh)
            if (j > maxJump) maxJump = j
        }
        return rms + max(0f, maxJump - 0.30f) * 0.65f
    }

    private fun parallelBandStats(pts: List<TrackPoint>): Pair<Float, Int> {
        if (pts.size < 4) return 0f to 0
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (p in pts) { if (p.yh < minY) minY = p.yh; if (p.yh > maxY) maxY = p.yh }
        val spanY = max(maxY - minY, 0.15f)
        val bandH = spanY / 3.2f
        var wideBands = 0; var maxBandDx = 0f
        for (k in 0..3) {
            val y0 = if (spanY > bandH) minY + k * (spanY - bandH) / 3f else minY
            val y1 = y0 + bandH
            var bMinX = Float.MAX_VALUE; var bMaxX = -Float.MAX_VALUE; var cnt = 0
            for (p in pts) {
                if (p.yh in y0..y1) {
                    if (p.xh < bMinX) bMinX = p.xh
                    if (p.xh > bMaxX) bMaxX = p.xh
                    cnt++
                }
            }
            if (cnt >= 2) {
                val dx = bMaxX - bMinX
                if (dx > maxBandDx) maxBandDx = dx
                if (dx > 0.18f) wideBands++
            }
        }
        return maxBandDx to wideBands
    }

    private fun splitClusterIntoLinearRoutes(
        comps: List<BlobComponent>,
        roiH: Int,
        depth: Int
    ): List<List<BlobComponent>> {
        if (comps.size < 4 || depth >= 3) return listOf(comps)
        val invH = 1f / roiH.coerceAtLeast(1).toFloat()
        val tpts = comps.map { c -> TrackPoint(c.cx * invH, c.cy * invH, c) }

        val (a0, b0) = fitXOfY(tpts)
        var sqAll = 0f
        for (p in tpts) { val e = p.xh - (a0 * p.yh + b0); sqAll += e * e }
        val rmsAll = sqrt(sqAll / tpts.size.toFloat())
        val (maxBandDx, wideBands) = parallelBandStats(tpts)

        val needsSplit = rmsAll > 0.075f ||
            (wideBands >= 2 && maxBandDx > 0.19f) ||
            (maxBandDx > 0.27f && rmsAll > 0.05f)
        if (!needsSplit) return listOf(comps)

        val xSorted = tpts.sortedBy { it.xh }
        var bestGap = -1f; var gapIdx = xSorted.size / 2
        for (i in 1 until xSorted.size - 2) {
            val g = xSorted[i + 1].xh - xSorted[i].xh
            if (g > bestGap) { bestGap = g; gapIdx = i + 1 }
        }
        val init1 = xSorted.subList(0, gapIdx) to xSorted.subList(gapIdx, xSorted.size)
        val init2 = tpts.filter { it.xh < a0 * it.yh + b0 } to tpts.filter { it.xh >= a0 * it.yh + b0 }

        var bestSplit: Pair<List<TrackPoint>, List<TrackPoint>>? = null
        var bestCost = Float.MAX_VALUE

        for ((ia, ib) in listOf(init1, init2)) {
            if (ia.size < 2 || ib.size < 2) continue
            var curA = ia; var curB = ib
            for (iter in 0 until 10) {
                val (laA, laB) = fitXOfY(curA)
                val (lbA, lbB) = fitXOfY(curB)
                val nextA = ArrayList<TrackPoint>(tpts.size)
                val nextB = ArrayList<TrackPoint>(tpts.size)
                for (hp in tpts) {
                    val da = abs(hp.xh - (laA * hp.yh + laB))
                    val db = abs(hp.xh - (lbA * hp.yh + lbB))
                    var nna = 1f
                    for (q in curA) {
                        if (q === hp) continue
                        val d = hypot(hp.xh - q.xh, (hp.yh - q.yh) * 0.75f)
                        if (d < nna) nna = d
                    }
                    var nnb = 1f
                    for (q in curB) {
                        if (q === hp) continue
                        val d = hypot(hp.xh - q.xh, (hp.yh - q.yh) * 0.75f)
                        if (d < nnb) nnb = d
                    }
                    if (da * 0.65f + nna * 0.35f <= db * 0.65f + nnb * 0.35f) nextA.add(hp) else nextB.add(hp)
                }
                if (nextA.size < 2 || nextB.size < 2) break
                curA = nextA; curB = nextB
            }
            if (curA.size < 2 || curB.size < 2) continue
            val cost = (trackCost(curA) * curA.size + trackCost(curB) * curB.size) / tpts.size.toFloat()
            if (cost < bestCost) { bestCost = cost; bestSplit = curA to curB }
        }

        val (finalA, finalB) = bestSplit ?: return listOf(comps)
        val (laA, laB) = fitXOfY(finalA)
        val (lbA, lbB) = fitXOfY(finalB)

        val yLo = max(finalA.minOf { it.yh }, finalB.minOf { it.yh })
        val yHi = min(finalA.maxOf { it.yh }, finalB.maxOf { it.yh })
        val trackSep = if (yHi > yLo) {
            val midY = 0.5f * (yLo + yHi)
            abs((laA * midY + laB) - (lbA * midY + lbB))
        } else {
            val meanXa = finalA.sumOf { it.xh.toDouble() }.toFloat() / finalA.size
            val meanXb = finalB.sumOf { it.xh.toDouble() }.toFloat() / finalB.size
            abs(meanXa - meanXb)
        }

        var sqA = 0f; for (p in finalA) { val e = p.xh - (laA * p.yh + laB); sqA += e * e }
        var sqB = 0f; for (p in finalB) { val e = p.xh - (lbA * p.yh + lbB); sqB += e * e }
        val combRms = sqrt((sqA + sqB) / tpts.size.toFloat())
        val rmsDrop = (rmsAll - combRms) / max(rmsAll, 1e-5f)

        return if (rmsDrop >= 0.35f && trackSep >= 0.13f) {
            splitClusterIntoLinearRoutes(finalA.map { it.comp }, roiH, depth + 1) +
                splitClusterIntoLinearRoutes(finalB.map { it.comp }, roiH, depth + 1)
        } else {
            listOf(comps)
        }
    }

    private fun extractAllChromaticHolds(img: ScaledImage, roi: ActiveRoi, matTopY: Float?): List<Hold> {
        val w = img.width
        val h = img.height
        val totalPixels = w * h
        val maxYPixel = if (matTopY != null) {
            ((matTopY - 0.008f) * h).toInt().coerceIn(roi.top + roi.height / 2, roi.bottom + 1)
        } else roi.bottom + 1
        val hsv = FloatArray(3)

        val weakMasks = ColorFamily.entries.associateWith { BooleanArray(totalPixels) }
        val strongMasks = ColorFamily.entries.associateWith { BooleanArray(totalPixels) }
        val strongCounts = ColorFamily.entries.associateWith { 0 }.toMutableMap()

        for (y in roi.top until maxYPixel) {
            val rowOff = y * w
            for (x in roi.left..roi.right) {
                val i = rowOff + x
                val cls = classifyPixelTier(img.pixels[i], hsv) ?: continue
                weakMasks[cls.family]!![i] = true
                if (cls.isStrong) {
                    strongMasks[cls.family]!![i] = true
                    strongCounts[cls.family] = (strongCounts[cls.family] ?: 0) + 1
                }
            }
        }

        val minHoldArea = max(11, (roi.area * 0.000032f).toInt())
        val maxHoldArea = (roi.area * 0.075f).toInt()
        val closeRadius = if (max(roi.width, roi.height) >= 480) 2 else 1
        val holds = mutableListOf<Hold>()

        for (family in ColorFamily.entries) {
            if ((strongCounts[family] ?: 0) < 16) continue
            val closed = erodeSep(dilateSep(weakMasks[family]!!, w, h, closeRadius), w, h, closeRadius)
            val comps = extractComponents(
                mask = closed,
                strongMask = strongMasks[family]!!,
                pixels = img.pixels,
                w = w,
                h = h,
                roi = roi,
                maxYPixel = maxYPixel,
                minArea = minHoldArea,
                maxArea = maxHoldArea,
                fallbackColorInt = Color.parseColor(family.fallbackHex),
                contourEps = 1.6f,
                smoothInflate = true,
                strictBorderFilter = true,
                requireStrongCore = true
            ).filter { c -> doesDominantHueMatchFamily(c.domHue, c.domSat, c.domVal, family) }

            for (comp in comps.take(45)) {
                val hex = rgbToHex(comp.avgR, comp.avgG, comp.avgB)
                val normArea = comp.area.toFloat() / roi.area.toFloat()
                holds.add(
                    Hold(
                        id = "fl_${family.name.lowercase(Locale.US)}_${UUID.randomUUID().toString().take(5)}",
                        x = (comp.cx / w.toFloat()).coerceIn(0.02f, 0.98f),
                        y = (comp.cy / h.toFloat()).coerceIn(0.02f, 0.98f),
                        role = HoldRole.HAND,
                        shape = guessShapeFromBlob(comp.bboxW, comp.bboxH, normArea),
                        colorHex = hex,
                        stepOrder = 1,
                        contour = comp.contour,
                        isWallFeature = false
                    )
                )
            }
        }
        return holds
    }

    // -----------------------------------------------------------------
    // v1.8 REBUILT WALL FEATURES (VOLUMES) DETECTOR
    // - Inpaints ONLY genuinely vivid plastic holds (chroma >= 52 & sat >= 0.38)
    //   so dark charcoal/navy-tinted volumes (chroma ~22..38) are NEVER erased!
    // - Dark-Excluded Integral-Image Wall Reference keeps high contrast even inside
    //   big dark triangles/pyramids & shaded overhangs!
    // - Disables brightMask on light/gray walls (eliminates false white-wall blobs!)
    // -----------------------------------------------------------------
    private fun isVividPlasticHoldPixel(pixel: Int, hsv: FloatArray): Boolean {
        val r = Color.red(pixel)
        val g = Color.green(pixel)
        val b = Color.blue(pixel)
        val chroma = max(r, max(g, b)) - min(r, min(g, b))
        if (chroma < 52) return false
        Color.RGBToHSV(r, g, b, hsv)
        val hue = hsv[0]; val sat = hsv[1]; val valB = hsv[2]
        if (sat < 0.38f || valB < 0.24f) return false
        // Preserve natural wooden volumes (moderate saturation orange/brown)
        if (hue in 14f..42f && sat < 0.58f) return false
        return true
    }

    private fun inpaintVividPlasticHolds(img: ScaledImage, roi: ActiveRoi): Pair<IntArray, BooleanArray> {
        val w = img.width
        val h = img.height
        val total = w * h
        val hsv = FloatArray(3)
        val rawHold = BooleanArray(total)
        for (y in roi.top..roi.bottom) {
            val rowOff = y * w
            for (x in roi.left..roi.right) {
                val i = rowOff + x
                if (isVividPlasticHoldPixel(img.pixels[i], hsv)) {
                    rawHold[i] = true
                }
            }
        }
        val holdMask = dilateSep(rawHold, w, h, radius = 2)
        val pixels = img.pixels.copyOf()
        val valid = BooleanArray(total) { !holdMask[it] }
        val nextPixels = pixels.copyOf()
        val nextValid = valid.copyOf()

        for (pass in 0 until 16) {
            var changed = false
            for (y in (roi.top + 1) until roi.bottom) {
                val row = y * w
                for (x in (roi.left + 1) until roi.right) {
                    val i = row + x
                    if (valid[i]) continue
                    var sr = 0; var sg = 0; var sb = 0; var cnt = 0
                    val n1 = i - 1; val n2 = i + 1; val n3 = i - w; val n4 = i + w
                    if (valid[n1]) { val p = pixels[n1]; sr += Color.red(p); sg += Color.green(p); sb += Color.blue(p); cnt++ }
                    if (valid[n2]) { val p = pixels[n2]; sr += Color.red(p); sg += Color.green(p); sb += Color.blue(p); cnt++ }
                    if (valid[n3]) { val p = pixels[n3]; sr += Color.red(p); sg += Color.green(p); sb += Color.blue(p); cnt++ }
                    if (valid[n4]) { val p = pixels[n4]; sr += Color.red(p); sg += Color.green(p); sb += Color.blue(p); cnt++ }
                    if (cnt > 0) {
                        nextPixels[i] = Color.rgb(sr / cnt, sg / cnt, sb / cnt)
                        nextValid[i] = true
                        changed = true
                    }
                }
            }
            System.arraycopy(nextPixels, 0, pixels, 0, total)
            System.arraycopy(nextValid, 0, valid, 0, total)
            if (!changed) break
        }
        return pixels to holdMask
    }

    private fun buildIntegralImage(values: FloatArray, rw: Int, rh: Int): DoubleArray {
        val iw = rw + 1
        val integ = DoubleArray(iw * (rh + 1))
        for (y in 0 until rh) {
            var rowSum = 0.0
            val srcRow = y * rw
            val dstRow = (y + 1) * iw
            val prevRow = y * iw
            for (x in 0 until rw) {
                rowSum += values[srcRow + x].toDouble()
                integ[dstRow + x + 1] = integ[prevRow + x + 1] + rowSum
            }
        }
        return integ
    }

    private fun queryBoxSum(integ: DoubleArray, rw: Int, rh: Int, cx: Int, cy: Int, r: Int): Double {
        val iw = rw + 1
        val x0 = (cx - r).coerceAtLeast(0)
        val y0 = (cy - r).coerceAtLeast(0)
        val x1 = (cx + r + 1).coerceAtMost(rw)
        val y1 = (cy + r + 1).coerceAtMost(rh)
        return integ[y1 * iw + x1] - integ[y0 * iw + x1] - integ[y1 * iw + x0] + integ[y0 * iw + x0]
    }

    private fun detectWallFeaturesFromScaled(
        img: ScaledImage,
        roi: ActiveRoi,
        matTopY: Float?
    ): List<Hold> {
        val w = img.width
        val h = img.height
        val rw = roi.width
        val rh = roi.height
        val roiArea = roi.area
        if (rw < 30 || rh < 30) return emptyList()

        // 1. Inpaint ONLY vivid plastic holds (dark charcoal volumes stay completely intact!)
        val (cleanPixels, vividHoldMask) = inpaintVividPlasticHolds(img, roi)

        // 2. Compute luma, chroma, saturation & warmth strictly inside active ROI
        val subLuma = FloatArray(roiArea)
        val subRB = FloatArray(roiArea)
        val subChroma = FloatArray(roiArea)
        val subSat = FloatArray(roiArea)
        val nonHoldLumas = ArrayList<Float>(roiArea / 4)
        val hsv = FloatArray(3)

        for (ry in 0 until rh) {
            val gy = roi.top + ry
            val gRow = gy * w + roi.left
            val sRow = ry * rw
            for (rx in 0 until rw) {
                val gi = gRow + rx
                val si = sRow + rx
                val p = cleanPixels[gi]
                val r = Color.red(p); val g = Color.green(p); val b = Color.blue(p)
                val lum = luma(r, g, b)
                val ch = (max(r, max(g, b)) - min(r, min(g, b))).toFloat()
                Color.RGBToHSV(r, g, b, hsv)
                subLuma[si] = lum
                subRB[si] = (r - b).toFloat()
                subChroma[si] = ch
                subSat[si] = hsv[1]
                if (!vividHoldMask[gi] && (rx and 1) == 0 && (ry and 1) == 0) {
                    nonHoldLumas.add(lum)
                }
            }
        }

        val globalWallMed = if (nonHoldLumas.isNotEmpty()) {
            nonHoldLumas.sort()
            nonHoldLumas[nonHoldLumas.size / 2]
        } else 140f

        // 3. Dark-Excluded Integral-Image Local Wall Reference:
        //    Only average non-dark wall pixels (luma >= max(50, globalWallMed * 0.55))
        //    so a big dark pyramid NEVER drags down its own surrounding wall reference!
        val wallFloor = max(50f, globalWallMed * 0.55f)
        val bgWeightedLuma = FloatArray(roiArea)
        val bgWeightCount = FloatArray(roiArea)
        val bgWeightedRB = FloatArray(roiArea)

        for (ry in 0 until rh) {
            val gy = roi.top + ry
            val gRow = gy * w + roi.left
            val sRow = ry * rw
            for (rx in 0 until rw) {
                val si = sRow + rx
                if (!vividHoldMask[gRow + rx] && subLuma[si] >= wallFloor) {
                    bgWeightedLuma[si] = subLuma[si]
                    bgWeightedRB[si] = subRB[si]
                    bgWeightCount[si] = 1f
                }
            }
        }

        val lumaSumInteg = buildIntegralImage(bgWeightedLuma, rw, rh)
        val rbSumInteg = buildIntegralImage(bgWeightedRB, rw, rh)
        val cntInteg = buildIntegralImage(bgWeightCount, rw, rh)
        val surrRad = max(16, (min(rw, rh) * 0.20f).roundToInt())

        // Vertical bounds inside ROI (leave bottom low volumes intact unless crash pad is clearly above)
        val yCutTop = (rh * 0.04f).toInt().coerceAtLeast(2)
        val yCutBot = if (matTopY != null) {
            (((matTopY - 0.01f) * h).toInt() - roi.top).coerceIn((rh * 0.65f).toInt(), rh - 2)
        } else {
            (rh * 0.92f).toInt().coerceAtMost(rh - 2)
        }

        // 4. Polarity-separated feature masks
        val darkMask = BooleanArray(roiArea)
        val woodMask = BooleanArray(roiArea)
        val brightMask = BooleanArray(roiArea)
        val allowBrightVolumes = globalWallMed < 82f // ONLY for genuinely black/dark climbing walls!

        for (ry in yCutTop until yCutBot) {
            val sRow = ry * rw
            for (rx in 2 until rw - 2) {
                val si = sRow + rx
                val ch = subChroma[si]
                if (ch >= 54f) continue // skip vivid plastic holds (NOTE: uses Chroma, NOT HSV sat!)

                val lum = subLuma[si]
                val rb = subRB[si]
                val sat = subSat[si]

                val cnt = queryBoxSum(cntInteg, rw, rh, rx, ry, surrRad).coerceAtLeast(1.0)
                val localWallLum = (queryBoxSum(lumaSumInteg, rw, rh, rx, ry, surrRad) / cnt).toFloat()
                val localWallRB = (queryBoxSum(rbSumInteg, rw, rh, rx, ry, surrRad) / cnt).toFloat()

                // Mask A: Dark / black / charcoal / dark-fiberglass volumes on light/gray/wood walls
                // Note: Does NOT filter by HSV saturation because dark shadows have high S with low Chroma!
                if (localWallLum >= 65f &&
                    (localWallLum - lum) >= 30f &&
                    lum <= localWallLum * 0.72f
                ) {
                    darkMask[si] = true
                }

                // Mask B: Warm natural wood / birch plywood volumes on cool/neutral gray walls
                if ((rb - localWallRB) >= 24f && sat in 0.16f..0.46f && lum in 65f..210f) {
                    woodMask[si] = true
                }

                // Mask C: Bright/white volumes ONLY when the entire climbing wall itself is dark/black
                if (allowBrightVolumes && (lum - localWallLum) >= 36f && sat < 0.25f) {
                    brightMask[si] = true
                }
            }
        }

        val minVolArea = max(40, (roiArea * 0.0026f).toInt())
        val maxVolArea = (roiArea * 0.11f).toInt()
        val closeR = 2 // 5x5 closes chalk streaks without merging adjacent triangular volumes!

        val masksToScan = if (allowBrightVolumes) {
            listOf(darkMask, woodMask, brightMask)
        } else {
            listOf(darkMask, woodMask)
        }

        val candidates = mutableListOf<Hold>()

        for (rawPolarityMask in masksToScan) {
            val closed = erodeSep(dilateSep(rawPolarityMask, rw, rh, closeR), rw, rh, closeR)
            val visited = BooleanArray(roiArea)
            val queue = ArrayDeque<Int>()
            val memberIdx = ArrayList<Int>(256)

            for (si in 0 until roiArea) {
                if (!closed[si] || visited[si]) continue
                memberIdx.clear()
                visited[si] = true
                queue.add(si)

                var minX = rw; var maxX = 0; var minY = rh; var maxY = 0
                var sumX = 0L; var sumY = 0L

                while (queue.isNotEmpty()) {
                    val c = queue.removeFirst()
                    memberIdx.add(c)
                    val x = c % rw; val y = c / rw
                    sumX += x; sumY += y
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y

                    if (x + 1 < rw && closed[c + 1] && !visited[c + 1]) { visited[c + 1] = true; queue.add(c + 1) }
                    if (x - 1 >= 0 && closed[c - 1] && !visited[c - 1]) { visited[c - 1] = true; queue.add(c - 1) }
                    if (y + 1 < rh && closed[c + rw] && !visited[c + rw]) { visited[c + rw] = true; queue.add(c + rw) }
                    if (y - 1 >= 0 && closed[c - rw] && !visited[c - rw]) { visited[c - rw] = true; queue.add(c - rw) }
                }

                val area = memberIdx.size
                if (area < minVolArea || area > maxVolArea) continue

                val bw = maxX - minX + 1
                val bh = maxY - minY + 1
                if (bw > rw * 0.38f || bh > rh * 0.38f) continue
                if (minX <= 2 || maxX >= rw - 3 || minY <= 2) continue

                val aspect = max(bw, bh).toFloat() / min(bw, bh).coerceAtLeast(1).toFloat()
                if (aspect > 3.5f) continue

                val pad = 2
                val lw = bw + pad * 2
                val lh = bh + pad * 2
                val localGrid = BooleanArray(lw * lh)
                for (idx in memberIdx) {
                    val lx = (idx % rw) - minX + pad
                    val ly = (idx / rw) - minY + pad
                    localGrid[ly * lw + lx] = true
                }
                val filled = fillHoles(localGrid, lw, lh)
                val filledArea = filled.count { it }
                if (filledArea > maxVolArea) continue

                val rawContour = traceOuterContour(filled, lw, lh)
                if (rawContour.size < 4) continue

                val hullArea = computeConvexHullArea(rawContour)
                val solidity = filledArea.toFloat() / hullArea.coerceAtLeast(1f)
                if (solidity < 0.50f) continue

                val simplified = rdpClosed(rawContour, eps = 3.0f)
                val normContour = simplified.map { (vx, vy) ->
                    val gx = (roi.left + minX - pad + vx).toFloat()
                    val gy = (roi.top + minY - pad + vy).toFloat()
                    NormPoint(
                        x = (gx / w.toFloat()).coerceIn(0.002f, 0.998f),
                        y = (gy / h.toFloat()).coerceIn(0.002f, 0.998f)
                    )
                }

                val cxNorm = ((roi.left + sumX.toFloat() / area.toFloat()) / w.toFloat()).coerceIn(0.03f, 0.97f)
                val cyNorm = ((roi.top + sumY.toFloat() / area.toFloat()) / h.toFloat()).coerceIn(0.03f, 0.97f)

                if (candidates.none { hypot(it.x - cxNorm, it.y - cyNorm) < 0.055f }) {
                    candidates.add(
                        Hold(
                            id = "feat_${candidates.size + 1}_${UUID.randomUUID().toString().take(4)}",
                            x = cxNorm,
                            y = cyNorm,
                            role = HoldRole.HAND,
                            shape = HoldShape.VOLUME,
                            colorHex = "#F97316",
                            stepOrder = candidates.size + 1,
                            note = "פיצ׳ר / ווליום קיר",
                            contour = normContour,
                            isWallFeature = true,
                            isSharpPolygon = true
                        )
                    )
                }
            }
        }

        return candidates
            .sortedByDescending { it.y }
            .take(12)
            .mapIndexed { idx, hld -> hld.copy(stepOrder = idx + 1) }
    }

    private fun computeConvexHullArea(pts: List<Pair<Int, Int>>): Float {
        if (pts.size < 3) return 1f
        val sorted = pts.distinct().sortedWith(compareBy<Pair<Int, Int>> { it.first }.thenBy { it.second })
        if (sorted.size < 3) return 1f

        fun cross(o: Pair<Int, Int>, a: Pair<Int, Int>, b: Pair<Int, Int>): Long {
            return (a.first - o.first).toLong() * (b.second - o.second).toLong() -
                (a.second - o.second).toLong() * (b.first - o.first).toLong()
        }

        val lower = ArrayList<Pair<Int, Int>>(sorted.size)
        for (p in sorted) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0L) {
                lower.removeAt(lower.lastIndex)
            }
            lower.add(p)
        }
        val upper = ArrayList<Pair<Int, Int>>(sorted.size)
        for (i in sorted.lastIndex downTo 0) {
            val p = sorted[i]
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0L) {
                upper.removeAt(upper.lastIndex)
            }
            upper.add(p)
        }
        val hull = ArrayList<Pair<Int, Int>>(lower.size + upper.size)
        for (i in 0 until lower.size - 1) hull.add(lower[i])
        for (i in 0 until upper.size - 1) hull.add(upper[i])
        if (hull.size < 3) return 1f

        var area2 = 0L
        for (i in hull.indices) {
            val p1 = hull[i]; val p2 = hull[(i + 1) % hull.size]
            area2 += p1.first.toLong() * p2.second.toLong() - p2.first.toLong() * p1.second.toLong()
        }
        return max(1f, abs(area2) * 0.5f)
    }

    private fun smoothAndInflateContour(
        contour: List<NormPoint>,
        inflateNormX: Float,
        inflateNormY: Float
    ): List<NormPoint> {
        if (contour.size < 3) return contour
        var cx = 0f; var cy = 0f
        for (p in contour) { cx += p.x; cy += p.y }
        cx /= contour.size; cy /= contour.size

        val inflated = contour.map { p ->
            val dx = p.x - cx; val dy = p.y - cy
            val dist = hypot(dx, dy).coerceAtLeast(1e-4f)
            NormPoint(
                x = (p.x + (dx / dist) * inflateNormX).coerceIn(0.002f, 0.998f),
                y = (p.y + (dy / dist) * inflateNormY).coerceIn(0.002f, 0.998f)
            )
        }

        if (inflated.size > 24) return inflated
        val n = inflated.size
        val smoothed = ArrayList<NormPoint>(n * 2)
        for (i in 0 until n) {
            val a = inflated[i]; val b = inflated[(i + 1) % n]
            smoothed.add(NormPoint(a.x * 0.75f + b.x * 0.25f, a.y * 0.75f + b.y * 0.25f))
            smoothed.add(NormPoint(a.x * 0.25f + b.x * 0.75f, a.y * 0.25f + b.y * 0.75f))
        }
        return smoothed
    }

    private fun estimateWallBackgroundRgb(img: ScaledImage, roi: ActiveRoi, matTopY: Float?): Triple<Int, Int, Int> {
        val w = img.width; val h = img.height
        val yStart = roi.top + (roi.height * 0.08f).toInt()
        val yEnd = if (matTopY != null) {
            (matTopY * h).toInt().coerceIn(yStart + 10, roi.bottom + 1)
        } else roi.top + (roi.height * 0.88f).toInt()
        val xStart = roi.left + (roi.width * 0.08f).toInt()
        val xEnd = roi.left + (roi.width * 0.92f).toInt()
        val hsv = FloatArray(3)
        val step = max(2, min(roi.width, roi.height) / 140)

        val rs = ArrayList<Int>(2048); val gs = ArrayList<Int>(2048); val bs = ArrayList<Int>(2048)
        var y = yStart
        while (y < yEnd) {
            val rowOff = y * w
            var x = xStart
            while (x < xEnd) {
                val p = img.pixels[rowOff + x]
                if (classifyPixelTier(p, hsv) == null) {
                    rs.add(Color.red(p)); gs.add(Color.green(p)); bs.add(Color.blue(p))
                }
                x += step
            }
            y += step
        }
        if (rs.isEmpty()) return Triple(160, 160, 160)
        rs.sort(); gs.sort(); bs.sort()
        val mid = rs.size / 2
        return Triple(rs[mid], gs[mid], bs[mid])
    }

    private fun detectAchromaticHoldsFromScaled(
        img: ScaledImage,
        roi: ActiveRoi,
        matTopY: Float?,
        existingChromatic: List<Hold>
    ): List<Hold> {
        val w = img.width; val h = img.height
        val totalPixels = w * h
        val maxYPixel = if (matTopY != null) {
            ((matTopY - 0.008f) * h).toInt().coerceIn(roi.top + roi.height / 2, roi.bottom + 1)
        } else roi.bottom + 1
        val (bgR, bgG, bgB) = estimateWallBackgroundRgb(img, roi, matTopY)
        val bgLuma = luma(bgR, bgG, bgB)
        val hsv = FloatArray(3)

        val darkMask = BooleanArray(totalPixels)
        val brightMask = BooleanArray(totalPixels)
        for (y in (roi.top + 4) until (maxYPixel - 4)) {
            val rowOff = y * w
            for (x in (roi.left + 4) until (roi.right - 4)) {
                val i = rowOff + x
                val p = img.pixels[i]
                if (classifyPixelTier(p, hsv) != null) continue
                val l = luma(Color.red(p), Color.green(p), Color.blue(p))
                if (l < 52f && bgLuma - l > 46f) darkMask[i] = true
                if (l > 224f && l - bgLuma > 46f) brightMask[i] = true
            }
        }

        val minArea = max(14, (roi.area * 0.000042f).toInt())
        val maxArea = (roi.area * 0.0075f).toInt()
        val results = mutableListOf<Hold>()

        for ((mask, hex, tag) in listOf(
            Triple(darkMask, "#334155", "dark"),
            Triple(brightMask, "#F8FAFC", "light")
        )) {
            val closed = erodeSep(dilateSep(mask, w, h, 1), w, h, 1)
            val comps = extractComponents(
                mask = closed,
                strongMask = mask,
                pixels = img.pixels,
                w = w,
                h = h,
                roi = roi,
                maxYPixel = maxYPixel,
                minArea = minArea,
                maxArea = maxArea,
                fallbackColorInt = Color.parseColor(hex),
                contourEps = 1.5f,
                smoothInflate = true,
                strictBorderFilter = true,
                requireStrongCore = false
            )
            for (c in comps.take(30)) {
                val nx = (c.cx / w.toFloat()).coerceIn(0.02f, 0.98f)
                val ny = (c.cy / h.toFloat()).coerceIn(0.02f, 0.98f)
                if (existingChromatic.none { hypot(it.x - nx, it.y - ny) < 0.020f }) {
                    val normArea = c.area.toFloat() / roi.area.toFloat()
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

    fun detectHoldAtPoint(
        bitmap: Bitmap,
        normX: Float,
        normY: Float,
        nextStepOrder: Int,
        role: HoldRole = HoldRole.HAND,
        featureMode: Boolean = false
    ): Hold? {
        val rawImg = prepareScaledImage(bitmap, maxDim = if (featureMode) 360 else 640)
        val roi = detectActiveRoi(rawImg)
        val img = if (featureMode) {
            ScaledImage(rawImg.width, rawImg.height, inpaintVividPlasticHolds(rawImg, roi).first)
        } else {
            rawImg
        }
        val w = img.width; val h = img.height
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
        val seedR = (sr / sc).toInt(); val seedG = (sg / sc).toInt(); val seedB = (sb / sc).toInt()
        val seedHsv = FloatArray(3)
        Color.RGBToHSV(seedR, seedG, seedB, seedHsv)

        val radFraction = if (featureMode) 0.28f else 0.14f
        val maxRad = (min(roi.width, roi.height) * radFraction).roundToInt().coerceIn(26, if (featureMode) 110 else 88)
        val winMinX = (seedX - maxRad).coerceAtLeast(roi.left)
        val winMaxX = (seedX + maxRad).coerceAtMost(roi.right)
        val winMinY = (seedY - maxRad).coerceAtLeast(roi.top)
        val winMaxY = (seedY + maxRad).coerceAtMost(roi.bottom)
        val winW = (winMaxX - winMinX + 1).coerceAtLeast(1)
        val winH = (winMaxY - winMinY + 1).coerceAtLeast(1)

        val seedChroma = max(seedR, max(seedG, seedB)) - min(seedR, min(seedG, seedB))
        val isChromatic = !featureMode && seedChroma >= 34 && seedHsv[1] >= 0.24f && seedHsv[2] >= 0.18f

        val flood = runLocalFlood(
            img, winMinX, winMinY, winW, winH,
            (seedX - winMinX).coerceIn(0, winW - 1),
            (seedY - winMinY).coerceIn(0, winH - 1),
            seedR, seedG, seedB, seedHsv,
            isChromatic = isChromatic,
            tight = false,
            featureMode = featureMode
        ) ?: runLocalFlood(
            img, winMinX, winMinY, winW, winH,
            (seedX - winMinX).coerceIn(0, winW - 1),
            (seedY - winMinY).coerceIn(0, winH - 1),
            seedR, seedG, seedB, seedHsv,
            isChromatic = isChromatic,
            tight = true,
            featureMode = featureMode
        ) ?: return null

        val morphRad = if (featureMode) 2 else 1
        val smoothed = fillHoles(erodeSep(dilateSep(flood.mask, winW, winH, morphRad), winW, winH, morphRad), winW, winH)
        val rawPts = traceOuterContour(smoothed, winW, winH)
        if (rawPts.size < 4) return null

        val simplified = rdpClosed(rawPts, eps = if (featureMode) 2.6f else 1.4f)
        val baseContour = simplified.map { (lx, ly) ->
            NormPoint(
                x = ((winMinX + lx) / w.toFloat()).coerceIn(0.005f, 0.995f),
                y = ((winMinY + ly) / h.toFloat()).coerceIn(0.005f, 0.995f)
            )
        }
        val finalContour = if (featureMode) {
            baseContour
        } else {
            smoothAndInflateContour(baseContour, 2.0f / w.toFloat(), 2.0f / h.toFloat())
        }

        val cx = ((winMinX + flood.meanLx) / w.toFloat()).coerceIn(0.02f, 0.98f)
        val cy = ((winMinY + flood.meanLy) / h.toFloat()).coerceIn(0.02f, 0.98f)
        val normArea = flood.area.toFloat() / roi.area.toFloat()
        val guessedShape = if (featureMode) HoldShape.VOLUME else guessShapeFromBlob(flood.bboxW, flood.bboxH, normArea)
        val hex = if (featureMode) "#F97316" else rgbToHex(seedR, seedG, seedB)

        return Hold(
            id = "${if (featureMode) "featwand" else "wand"}_${UUID.randomUUID().toString().take(6)}",
            x = cx,
            y = cy,
            role = role,
            shape = guessedShape,
            colorHex = hex,
            rotationDeg = 0f,
            scale = 1.0f,
            stepOrder = nextStepOrder,
            note = if (featureMode) "פיצ׳ר / ווליום קיר" else "",
            contour = finalContour,
            isWallFeature = featureMode,
            isSharpPolygon = featureMode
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
        val maxAllowed = (winTotal * if (featureMode) 0.56f else 0.48f).toInt()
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

        val hueTol = if (tight) 15f else 22f
        val satTol = if (tight) 0.30f else 0.44f
        val valTol = if (tight) 0.34f else 0.48f
        val rgbChromaticTol = if (tight) 38f else 56f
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
            val lx = idx % winW; val ly = idx / winW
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

        if (area < if (featureMode) 45 else 9) return null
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
        val domHue: Float,
        val domSat: Float,
        val domVal: Float,
        val contour: List<NormPoint>
    )

    private fun extractComponents(
        mask: BooleanArray,
        strongMask: BooleanArray,
        pixels: IntArray,
        w: Int,
        h: Int,
        roi: ActiveRoi,
        maxYPixel: Int,
        minArea: Int,
        maxArea: Int,
        fallbackColorInt: Int,
        contourEps: Float = 1.5f,
        smoothInflate: Boolean = true,
        strictBorderFilter: Boolean = true,
        requireStrongCore: Boolean = true
    ): List<BlobComponent> {
        val visited = BooleanArray(w * h)
        val queue = ArrayDeque<Int>()
        val results = mutableListOf<BlobComponent>()
        val memberIndices = ArrayList<Int>(256)
        val tmpHsv = FloatArray(3)

        for (y in roi.top until maxYPixel) {
            val rowOff = y * w
            for (x in roi.left..roi.right) {
                val i = rowOff + x
                if (!mask[i] || visited[i]) continue

                memberIndices.clear()
                visited[i] = true
                queue.add(i)

                var minX = w; var maxX = 0; var minY = h; var maxY = 0
                var sumX = 0L; var sumY = 0L
                var sumR = 0L; var sumG = 0L; var sumB = 0L
                var strongCount = 0

                while (queue.isNotEmpty()) {
                    val curr = queue.removeFirst()
                    memberIndices.add(curr)
                    val cxPx = curr % w
                    val cyPx = curr / w
                    if (cxPx < minX) minX = cxPx
                    if (cxPx > maxX) maxX = cxPx
                    if (cyPx < minY) minY = cyPx
                    if (cyPx > maxY) maxY = cyPx
                    sumX += cxPx; sumY += cyPx

                    if (strongMask[curr]) {
                        val p = pixels[curr]
                        sumR += Color.red(p); sumG += Color.green(p); sumB += Color.blue(p)
                        strongCount++
                    }

                    if (cxPx + 1 <= roi.right && mask[curr + 1] && !visited[curr + 1]) { visited[curr + 1] = true; queue.add(curr + 1) }
                    if (cxPx - 1 >= roi.left && mask[curr - 1] && !visited[curr - 1]) { visited[curr - 1] = true; queue.add(curr - 1) }
                    if (cyPx + 1 < maxYPixel && mask[curr + w] && !visited[curr + w]) { visited[curr + w] = true; queue.add(curr + w) }
                    if (cyPx - 1 >= roi.top && mask[curr - w] && !visited[curr - w]) { visited[curr - w] = true; queue.add(curr - w) }
                }

                val area = memberIndices.size
                if (area < minArea || area > maxArea) continue
                if (requireStrongCore && strongCount < max(5, (area * 0.12f).toInt())) continue

                val bw = maxX - minX + 1
                val bh = maxY - minY + 1
                val cx = sumX.toFloat() / area.toFloat()
                val cy = sumY.toFloat() / area.toFloat()
                val aspect = max(bw, bh).toFloat() / min(bw, bh).coerceAtLeast(1).toFloat()
                val fillRatio = area.toFloat() / (bw * bh).coerceAtLeast(1).toFloat()

                if (strictBorderFilter) {
                    val touchesRoiEdge = minX <= roi.left + 2 || maxX >= roi.right - 2 ||
                        minY <= roi.top + 2 || maxY >= maxYPixel - 3
                    if (touchesRoiEdge) continue

                    val relX = (cx - roi.left) / roi.width.toFloat()
                    val relY = (cy - roi.top) / roi.height.toFloat()
                    val inOuterMargin = relX < 0.032f || relX > 0.968f || relY < 0.025f
                    if (inOuterMargin && (aspect > 2.2f || fillRatio < 0.45f)) continue
                }

                if (bw > roi.width * 0.44f || bh > roi.height * 0.44f) continue
                if (aspect > 5.5f && fillRatio < 0.26f) continue

                val pad = 2
                val lw = bw + pad * 2
                val lh = bh + pad * 2
                val localGrid = BooleanArray(lw * lh)
                for (idx in memberIndices) {
                    val lx = (idx % w) - minX + pad
                    val ly = (idx / w) - minY + pad
                    localGrid[ly * lw + lx] = true
                }
                val filled = dilateSep(fillHoles(localGrid, lw, lh), lw, lh, radius = 1)
                val rawContour = traceOuterContour(filled, lw, lh)
                if (rawContour.size < 4) continue

                val simplified = rdpClosed(rawContour, eps = contourEps)
                val baseContour = simplified.map { (vx, vy) ->
                    val gx = (minX - pad + vx).toFloat()
                    val gy = (minY - pad + vy).toFloat()
                    NormPoint(
                        x = (gx / w.toFloat()).coerceIn(0.002f, 0.998f),
                        y = (gy / h.toFloat()).coerceIn(0.002f, 0.998f)
                    )
                }
                val finalContour = if (smoothInflate) {
                    smoothAndInflateContour(baseContour, 2.2f / w.toFloat(), 2.2f / h.toFloat())
                } else baseContour

                val avgR: Int; val avgG: Int; val avgB: Int
                if (strongCount > 0) {
                    avgR = (sumR / strongCount).toInt().coerceIn(0, 255)
                    avgG = (sumG / strongCount).toInt().coerceIn(0, 255)
                    avgB = (sumB / strongCount).toInt().coerceIn(0, 255)
                } else {
                    avgR = Color.red(fallbackColorInt)
                    avgG = Color.green(fallbackColorInt)
                    avgB = Color.blue(fallbackColorInt)
                }

                // Compute true dominant HSV from the hold's mean core RGB
                Color.RGBToHSV(avgR, avgG, avgB, tmpHsv)

                results.add(
                    BlobComponent(
                        area = area,
                        cx = cx,
                        cy = cy,
                        bboxW = bw,
                        bboxH = bh,
                        avgR = avgR,
                        avgG = avgG,
                        avgB = avgB,
                        domHue = tmpHsv[0],
                        domSat = tmpHsv[1],
                        domVal = tmpHsv[2],
                        contour = finalContour
                    )
                )
            }
        }
        return results
    }

    private fun dilateSep(src: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
        if (radius <= 0) return src
        val tmp = BooleanArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            var count = 0
            val initEnd = min(radius, w - 1)
            for (x in 0..initEnd) if (src[row + x]) count++
            for (x in 0 until w) {
                if (count > 0) tmp[row + x] = true
                val addIdx = x + radius + 1
                if (addIdx < w && src[row + addIdx]) count++
                val remIdx = x - radius
                if (remIdx >= 0 && src[row + remIdx]) count--
            }
        }
        val out = BooleanArray(w * h)
        for (x in 0 until w) {
            var count = 0
            val initEnd = min(radius, h - 1)
            for (y in 0..initEnd) if (tmp[y * w + x]) count++
            for (y in 0 until h) {
                if (count > 0) out[y * w + x] = true
                val addY = y + radius + 1
                if (addY < h && tmp[addY * w + x]) count++
                val remY = y - radius
                if (remY >= 0 && tmp[remY * w + x]) count--
            }
        }
        return out
    }

    private fun erodeSep(src: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
        if (radius <= 0) return src
        val tmp = BooleanArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            var count = 0; var winSize = 0
            val initEnd = min(radius, w - 1)
            for (x in 0..initEnd) { winSize++; if (src[row + x]) count++ }
            for (x in 0 until w) {
                if (count == winSize) tmp[row + x] = true
                val addIdx = x + radius + 1
                if (addIdx < w) { winSize++; if (src[row + addIdx]) count++ }
                val remIdx = x - radius
                if (remIdx >= 0) { winSize--; if (src[row + remIdx]) count-- }
            }
        }
        val out = BooleanArray(w * h)
        for (x in 0 until w) {
            var count = 0; var winSize = 0
            val initEnd = min(radius, h - 1)
            for (y in 0..initEnd) { winSize++; if (tmp[y * w + x]) count++ }
            for (y in 0 until h) {
                if (count == winSize) out[y * w + x] = true
                val addY = y + radius + 1
                if (addY < h) { winSize++; if (tmp[addY * w + x]) count++ }
                val remY = y - radius
                if (remY >= 0) { winSize--; if (tmp[remY * w + x]) count-- }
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
            val ddx = pts[i].first - p0.first; val ddy = pts[i].second - p0.second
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
            normArea > 0.022f -> HoldShape.VOLUME
            normArea < 0.00065f -> HoldShape.FOOTHOLD
            ratio > 1.85f -> HoldShape.CRIMP
            ratio < 0.58f -> HoldShape.PINCH
            normArea > 0.0065f -> HoldShape.SLOPER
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
