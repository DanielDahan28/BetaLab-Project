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
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * High-resolution on-device climbing CV engine (pure Kotlin):
 * 1. 720px scan with O(N) separable morphology & chalk-aware 2-tier HSV hysteresis
 * 2. Two-stage route separation: tighter spatial clustering + linear/continuous path decomposition
 *    (splits multiple same-color routes even when bridged or parallel, without splitting diagonal/S-curves)
 * 3. Rebuilt Wall Features (Volumes) detector:
 *    - Inpaints plastic holds bolted on top of volumes so they never break volume continuity
 *    - Local 5x7 block-median wall background handles uneven overhang gym lighting
 *    - Multi-cue fusion (3D facet shading, warm wood shift, chalk contrast, Sobel edges) + closing + hole-fill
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

    /**
     * Chalk-aware two-tier HSV classification:
     * - Strong tier: vivid plastic hold pixels (clean rim/side of holds)
     * - Weak tier: chalk-dusted holds (lower saturation + higher brightness) and shadowed/small edges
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

        // Reject pure shadows and completely neutral gray/white wall pixels
        if (valB < 0.12f || sat < 0.14f || chroma < 16) return null

        // Bright chalk-dusted pixels (valB >= 0.52) keep their hue even at lower saturation!
        val chalkBoost = if (valB >= 0.52f && chroma >= 22) 0.05f else 0f

        return when {
            hue < 14f || hue >= 340f -> when {
                sat >= 0.30f && valB >= 0.17f -> PixelClass(ColorFamily.RED, true)
                sat >= (0.19f - chalkBoost) && valB >= 0.18f -> PixelClass(ColorFamily.RED, false)
                else -> null
            }
            hue in 14f..36f -> when {
                // Keep natural plywood/wooden volumes out of orange strong tier
                sat >= 0.52f && valB >= 0.32f -> PixelClass(ColorFamily.ORANGE, true)
                sat >= (0.34f - chalkBoost) && valB >= 0.32f -> PixelClass(ColorFamily.ORANGE, false)
                else -> null
            }
            hue in 36f..68f -> when {
                sat >= 0.44f && valB >= 0.38f -> PixelClass(ColorFamily.YELLOW, true)
                sat >= (0.28f - chalkBoost) && valB >= 0.38f -> PixelClass(ColorFamily.YELLOW, false)
                else -> null
            }
            hue in 68f..166f -> when {
                sat >= 0.25f && valB >= 0.15f -> PixelClass(ColorFamily.GREEN, true)
                sat >= (0.17f - chalkBoost) && valB >= 0.16f -> PixelClass(ColorFamily.GREEN, false)
                else -> null
            }
            hue in 166f..256f -> when {
                sat >= 0.26f && valB >= 0.15f -> PixelClass(ColorFamily.BLUE, true)
                sat >= (0.18f - chalkBoost) && valB >= 0.16f -> PixelClass(ColorFamily.BLUE, false)
                else -> null
            }
            hue in 256f..306f -> when {
                sat >= 0.24f && valB >= 0.15f -> PixelClass(ColorFamily.PURPLE, true)
                sat >= (0.17f - chalkBoost) && valB >= 0.16f -> PixelClass(ColorFamily.PURPLE, false)
                else -> null
            }
            hue in 306f..340f -> when {
                sat >= 0.24f && valB >= 0.22f -> PixelClass(ColorFamily.PINK, true)
                sat >= (0.17f - chalkBoost) && valB >= 0.22f -> PixelClass(ColorFamily.PINK, false)
                else -> null
            }
            else -> null
        }
    }

    /**
     * Full scan: spatially & linearly separated color routes + hold-inpainted wall features.
     */
    fun scanWallFull(bitmap: Bitmap): FullWallScanResult {
        val img = prepareScaledImage(bitmap, maxDim = 720)
        val matTopY = detectMatTopY(img)
        val routes = detectRoutesFromScaled(img, matTopY)
        val featImg = prepareScaledImage(bitmap, maxDim = 300)
        val features = detectWallFeaturesFromScaled(featImg, matTopY)
        return FullWallScanResult(
            routes = routes,
            features = features
        )
    }

    /**
     * Standalone wall-feature (volumes) scan.
     */
    fun detectWallFeatures(bitmap: Bitmap): List<Hold> {
        val img = prepareScaledImage(bitmap, maxDim = 300)
        val matTopY = detectMatTopY(img)
        return detectWallFeaturesFromScaled(img, matTopY)
    }

    /**
     * Opt-in Flash mode: detects ALL holds on the wall (high-res chromatic + black/white + features).
     */
    fun detectAllHoldsOnWall(bitmap: Bitmap): List<Hold> {
        val img = prepareScaledImage(bitmap, maxDim = 720)
        val matTopY = detectMatTopY(img)

        val chromaticHolds = extractAllChromaticHolds(img, matTopY)
        val achromaticHolds = detectAchromaticHoldsFromScaled(img, matTopY, chromaticHolds)
        val featImg = prepareScaledImage(bitmap, maxDim = 300)
        val features = detectWallFeaturesFromScaled(featImg, matTopY)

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

    private fun detectMatTopY(img: ScaledImage): Float? {
        val w = img.width
        val h = img.height
        val startRow = (h * 0.68f).toInt().coerceIn(4, h - 10)
        val rowCount = h - startRow
        if (rowCount < 14) return null

        val meanR = FloatArray(rowCount)
        val meanG = FloatArray(rowCount)
        val meanB = FloatArray(rowCount)

        for (i in 0 until rowCount) {
            val y = startRow + i
            var sr = 0L; var sg = 0L; var sb = 0L
            val rowOff = y * w
            for (x in 0 until w) {
                val p = img.pixels[rowOff + x]
                sr += Color.red(p); sg += Color.green(p); sb += Color.blue(p)
            }
            meanR[i] = sr.toFloat() / w
            meanG[i] = sg.toFloat() / w
            meanB[i] = sb.toFloat() / w
        }

        val win = max(3, (h * 0.01f).toInt())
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
            val dr = (ar - br) * inv
            val dg = (ag - bg) * inv
            val db = (ab - bb) * inv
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
     * Detects routes grouped by color AND separated into distinct continuous bottom-to-top
     * climbing paths whenever multiple routes share the same color.
     */
    private fun detectRoutesFromScaled(
        img: ScaledImage,
        matTopY: Float?
    ): List<DetectedRouteCandidate> {
        val w = img.width
        val h = img.height
        val totalPixels = w * h
        val maxYPixel = if (matTopY != null) ((matTopY - 0.008f) * h).toInt().coerceIn(h / 2, h) else h
        val hsv = FloatArray(3)

        val weakMasks = ColorFamily.entries.associateWith { BooleanArray(totalPixels) }
        val strongMasks = ColorFamily.entries.associateWith { BooleanArray(totalPixels) }
        val strongCounts = ColorFamily.entries.associateWith { 0 }.toMutableMap()

        for (y in 0 until maxYPixel) {
            val rowOff = y * w
            for (x in 0 until w) {
                val i = rowOff + x
                val cls = classifyPixelTier(img.pixels[i], hsv) ?: continue
                weakMasks[cls.family]!![i] = true
                if (cls.isStrong) {
                    strongMasks[cls.family]!![i] = true
                    strongCounts[cls.family] = (strongCounts[cls.family] ?: 0) + 1
                }
            }
        }

        val minFamilyStrongPixels = max(25, (totalPixels * 0.00016f).toInt())
        val minHoldArea = max(11, (totalPixels * 0.000030f).toInt())
        val maxHoldArea = (totalPixels * 0.075f).toInt()
        val closeRadius = if (max(w, h) >= 520) 2 else 1

        val allCandidates = mutableListOf<DetectedRouteCandidate>()

        for (family in ColorFamily.entries) {
            if ((strongCounts[family] ?: 0) < minFamilyStrongPixels) continue
            val weak = weakMasks[family]!!
            val strong = strongMasks[family]!!
            val fallbackColorInt = Color.parseColor(family.fallbackHex)

            val closed = erodeSep(dilateSep(weak, w, h, closeRadius), w, h, closeRadius)
            val comps = extractComponents(
                mask = closed,
                strongMask = strong,
                pixels = img.pixels,
                w = w,
                h = h,
                maxYPixel = maxYPixel,
                minArea = minHoldArea,
                maxArea = maxHoldArea,
                fallbackColorInt = fallbackColorInt,
                contourEps = 1.5f,
                strictBorderFilter = true,
                requireStrongCore = true
            )

            if (comps.size < 2) continue

            // Stage 1: Tighter spatial clustering (separates distant routes immediately)
            val spatialGroups = splitIntoSpatialClusters(comps, h)
            // Stage 2: Linear/continuous path decomposition (splits parallel/bridged same-color routes!)
            val routeClusters = spatialGroups
                .flatMap { group -> splitClusterIntoLinearRoutes(group, w, h, depth = 0) }
                .filter { it.size >= 2 }
                .sortedBy { cluster -> cluster.map { it.cx }.average() }

            if (routeClusters.isEmpty()) continue

            routeClusters.forEachIndexed { clusterIdx, cluster ->
                val sortedComps = cluster
                    .sortedByDescending { it.cy }
                    .take(36)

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
                    val normArea = comp.area.toFloat() / totalPixels.toFloat()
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
                        isWallFeature = false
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

    /**
     * Stage 1: Tighter anisotropic spatial clustering (in image-height units).
     */
    private fun splitIntoSpatialClusters(
        comps: List<BlobComponent>,
        h: Int
    ): List<List<BlobComponent>> {
        val n = comps.size
        if (n <= 1) return listOf(comps)

        val visited = BooleanArray(n)
        val clusters = mutableListOf<List<BlobComponent>>()
        val q = ArrayDeque<Int>()
        val invH = 1f / h.coerceAtLeast(1).toFloat()

        // Tighter horizontal corridor (0.16*H) separates neighboring same-color routes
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

    // -----------------------------------------------------------------
    // Stage 2: Linear / Continuous Climbing-Path Decomposition
    // Detects non-linear / multi-track blobs and splits them into clean
    // bottom-to-top continuous routes via regularized K=2 line EM.
    // -----------------------------------------------------------------
    private data class TrackPoint(
        val xh: Float, // X in image-height units
        val yh: Float, // Y in image-height units (0..1)
        val comp: BlobComponent
    )

    private fun fitXOfY(pts: List<TrackPoint>): Pair<Float, Float> {
        val n = pts.size
        if (n == 0) return 0f to 0.5f
        var sumX = 0f; var sumY = 0f
        for (p in pts) { sumX += p.xh; sumY += p.yh }
        val mx = sumX / n
        val my = sumY / n
        var num = 0f; var den = 0f
        for (p in pts) {
            val dy = p.yh - my
            num += dy * (p.xh - mx)
            den += dy * dy
        }
        // Ridge regularization prevents 2-3 point groups from forming spurious near-horizontal bridges
        val reg = if (n <= 3) 0.035f else 0.012f
        val a = (num / (den + reg)).coerceIn(-1.15f, 1.15f)
        val b = mx - a * my
        return a to b
    }

    private fun trackCost(pts: List<TrackPoint>): Float {
        val n = pts.size
        if (n == 0) return 1f
        if (n == 1) return 0.09f
        val (a, b) = fitXOfY(pts)
        var sqErr = 0f
        for (p in pts) {
            val err = p.xh - (a * p.yh + b)
            sqErr += err * err
        }
        val rms = if (n > 2) {
            sqrt(sqErr / (n - 1).toFloat())
        } else {
            sqrt(sqErr / n.toFloat()) + 0.025f
        }
        val ordered = pts.sortedByDescending { it.yh }
        var maxJump = 0f
        for (i in 0 until ordered.lastIndex) {
            val j = hypot(ordered[i + 1].xh - ordered[i].xh, ordered[i + 1].yh - ordered[i].yh)
            if (j > maxJump) maxJump = j
        }
        val jumpPenalty = max(0f, maxJump - 0.30f) * 0.65f
        return rms + jumpPenalty
    }

    private fun parallelBandStats(pts: List<TrackPoint>): Pair<Float, Int> {
        if (pts.size < 4) return 0f to 0
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (p in pts) {
            if (p.yh < minY) minY = p.yh
            if (p.yh > maxY) maxY = p.yh
        }
        val spanY = max(maxY - minY, 0.15f)
        val bandH = spanY / 3.2f
        var wideBands = 0
        var maxBandDx = 0f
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
        w: Int,
        h: Int,
        depth: Int
    ): List<List<BlobComponent>> {
        if (comps.size < 4 || depth >= 3) return listOf(comps)
        val invH = 1f / h.coerceAtLeast(1).toFloat()
        val tpts = comps.map { c -> TrackPoint(c.cx * invH, c.cy * invH, c) }

        val (a0, b0) = fitXOfY(tpts)
        var sqAll = 0f
        for (p in tpts) {
            val e = p.xh - (a0 * p.yh + b0)
            sqAll += e * e
        }
        val rmsAll = sqrt(sqAll / tpts.size.toFloat())
        val (maxBandDx, wideBands) = parallelBandStats(tpts)

        // Single linear/diagonal/S-curve route has low RMS and narrow horizontal bands
        val needsSplit = rmsAll > 0.075f ||
            (wideBands >= 2 && maxBandDx > 0.19f) ||
            (maxBandDx > 0.27f && rmsAll > 0.05f)
        if (!needsSplit) return listOf(comps)

        // Init 1: Largest X-valley gap (ideal for parallel routes)
        val xSorted = tpts.sortedBy { it.xh }
        var bestGap = -1f
        var gapIdx = xSorted.size / 2
        for (i in 1 until xSorted.size - 2) {
            val g = xSorted[i + 1].xh - xSorted[i].xh
            if (g > bestGap) { bestGap = g; gapIdx = i + 1 }
        }
        val init1 = xSorted.subList(0, gapIdx) to xSorted.subList(gapIdx, xSorted.size)
        // Init 2: Left vs right of global regression line (ideal for parallel diagonal / V-routes)
        val init2 = tpts.filter { it.xh < a0 * it.yh + b0 } to tpts.filter { it.xh >= a0 * it.yh + b0 }

        var bestSplit: Pair<List<TrackPoint>, List<TrackPoint>>? = null
        var bestCost = Float.MAX_VALUE

        for ((ia, ib) in listOf(init1, init2)) {
            if (ia.size < 2 || ib.size < 2) continue
            var curA = ia
            var curB = ib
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
                    if (da * 0.65f + nna * 0.35f <= db * 0.65f + nnb * 0.35f) {
                        nextA.add(hp)
                    } else {
                        nextB.add(hp)
                    }
                }
                if (nextA.size < 2 || nextB.size < 2) break
                curA = nextA
                curB = nextB
            }
            if (curA.size < 2 || curB.size < 2) continue
            val cost = (trackCost(curA) * curA.size + trackCost(curB) * curB.size) / tpts.size.toFloat()
            if (cost < bestCost) {
                bestCost = cost
                bestSplit = curA to curB
            }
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
            splitClusterIntoLinearRoutes(finalA.map { it.comp }, w, h, depth + 1) +
                splitClusterIntoLinearRoutes(finalB.map { it.comp }, w, h, depth + 1)
        } else {
            listOf(comps)
        }
    }

    private fun extractAllChromaticHolds(img: ScaledImage, matTopY: Float?): List<Hold> {
        val w = img.width
        val h = img.height
        val totalPixels = w * h
        val maxYPixel = if (matTopY != null) ((matTopY - 0.008f) * h).toInt().coerceIn(h / 2, h) else h
        val hsv = FloatArray(3)

        val weakMasks = ColorFamily.entries.associateWith { BooleanArray(totalPixels) }
        val strongMasks = ColorFamily.entries.associateWith { BooleanArray(totalPixels) }
        val strongCounts = ColorFamily.entries.associateWith { 0 }.toMutableMap()

        for (y in 0 until maxYPixel) {
            val rowOff = y * w
            for (x in 0 until w) {
                val i = rowOff + x
                val cls = classifyPixelTier(img.pixels[i], hsv) ?: continue
                weakMasks[cls.family]!![i] = true
                if (cls.isStrong) {
                    strongMasks[cls.family]!![i] = true
                    strongCounts[cls.family] = (strongCounts[cls.family] ?: 0) + 1
                }
            }
        }

        val minHoldArea = max(11, (totalPixels * 0.000030f).toInt())
        val maxHoldArea = (totalPixels * 0.075f).toInt()
        val closeRadius = if (max(w, h) >= 520) 2 else 1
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
                maxYPixel = maxYPixel,
                minArea = minHoldArea,
                maxArea = maxHoldArea,
                fallbackColorInt = Color.parseColor(family.fallbackHex),
                contourEps = 1.5f,
                strictBorderFilter = true,
                requireStrongCore = true
            )
            for (comp in comps.take(45)) {
                val hex = rgbToHex(comp.avgR, comp.avgG, comp.avgB)
                val normArea = comp.area.toFloat() / totalPixels.toFloat()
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
    // Rebuilt Wall Features (Volumes) Detector:
    // Handles chalk-dirty wooden/painted/matte volumes AND plastic holds
    // bolted right on top of them!
    // -----------------------------------------------------------------
    private fun inpaintPlasticHolds(img: ScaledImage): IntArray {
        val w = img.width
        val h = img.height
        val total = w * h
        val hsv = FloatArray(3)
        val rawHold = BooleanArray(total)
        for (i in 0 until total) {
            if (classifyPixelTier(img.pixels[i], hsv)?.isStrong == true) {
                rawHold[i] = true
            }
        }
        // Dilate hold mask by 2px to also cover anti-aliased colored fringes around holds
        val holdMask = dilateSep(rawHold, w, h, radius = 2)
        val pixels = img.pixels.copyOf()
        val valid = BooleanArray(total) { !holdMask[it] }

        // Fast multi-pass diffusion fills bolted-hold cutouts with the underlying volume/wall color
        val nextPixels = pixels.copyOf()
        val nextValid = valid.copyOf()
        for (pass in 0 until 18) {
            var changed = false
            for (y in 1 until h - 1) {
                val row = y * w
                for (x in 1 until w - 1) {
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
        return pixels
    }

    private fun detectWallFeaturesFromScaled(
        img: ScaledImage,
        matTopY: Float?
    ): List<Hold> {
        val w = img.width
        val h = img.height
        val totalPixels = w * h
        val maxYPixel = ((matTopY ?: 0.90f) * h).toInt().coerceIn(h / 2, h)

        // Step 1: Inpaint plastic holds so holds bolted on volumes don't slice them apart
        val cleanPixels = inpaintPlasticHolds(img)

        // Step 2: Coarse 5x7 local background RGB grid (handles uneven lighting on overhangs!)
        val gxN = 5
        val gyN = 7
        val cellW = w.toFloat() / gxN
        val cellH = maxYPixel.toFloat() / gyN
        val bgGridR = FloatArray(gxN * gyN) { 160f }
        val bgGridG = FloatArray(gxN * gyN) { 160f }
        val bgGridB = FloatArray(gxN * gyN) { 160f }

        val rs = ArrayList<Int>(512)
        val gs = ArrayList<Int>(512)
        val bs = ArrayList<Int>(512)
        for (gy in 0 until gyN) {
            val y0 = (gy * cellH).toInt().coerceIn(0, maxYPixel - 1)
            val y1 = ((gy + 1) * cellH).toInt().coerceIn(y0 + 1, maxYPixel)
            for (gx in 0 until gxN) {
                val x0 = (gx * cellW).toInt().coerceIn(0, w - 1)
                val x1 = ((gx + 1) * cellW).toInt().coerceIn(x0 + 1, w)
                rs.clear(); gs.clear(); bs.clear()
                var y = y0
                while (y < y1) {
                    val rowOff = y * w
                    var x = x0
                    while (x < x1) {
                        val p = cleanPixels[rowOff + x]
                        rs.add(Color.red(p)); gs.add(Color.green(p)); bs.add(Color.blue(p))
                        x += 2
                    }
                    y += 2
                }
                if (rs.isNotEmpty()) {
                    rs.sort(); gs.sort(); bs.sort()
                    val m = rs.size / 2
                    val idx = gy * gxN + gx
                    bgGridR[idx] = rs[m].toFloat()
                    bgGridG[idx] = gs[m].toFloat()
                    bgGridB[idx] = bs[m].toFloat()
                }
            }
        }

        fun sampleLocalBg(x: Int, y: Int, out: FloatArray) {
            val fx = ((x / cellW) - 0.5f).coerceIn(0f, (gxN - 1.001f))
            val fy = ((y / cellH) - 0.5f).coerceIn(0f, (gyN - 1.001f))
            val ix = fx.toInt(); val iy = fy.toInt()
            val tx = fx - ix; val ty = fy - iy
            val ix1 = min(gxN - 1, ix + 1); val iy1 = min(gyN - 1, iy + 1)
            val i00 = iy * gxN + ix; val i10 = iy * gxN + ix1
            val i01 = iy1 * gxN + ix; val i11 = iy1 * gxN + ix1
            val w00 = (1f - tx) * (1f - ty); val w10 = tx * (1f - ty)
            val w01 = (1f - tx) * ty; val w11 = tx * ty
            out[0] = bgGridR[i00] * w00 + bgGridR[i10] * w10 + bgGridR[i01] * w01 + bgGridR[i11] * w11
            out[1] = bgGridG[i00] * w00 + bgGridG[i10] * w10 + bgGridG[i01] * w01 + bgGridG[i11] * w11
            out[2] = bgGridB[i00] * w00 + bgGridB[i10] * w10 + bgGridB[i01] * w01 + bgGridB[i11] * w11
        }

        // Step 3: Multi-cue feature mask (local shading + warm wood shift + chalk contrast + 3D Sobel edges)
        val lumaArr = FloatArray(totalPixels) { i ->
            val p = cleanPixels[i]
            luma(Color.red(p), Color.green(p), Color.blue(p))
        }
        val interiorMask = BooleanArray(totalPixels)
        val combinedMask = BooleanArray(totalPixels)
        val bgTmp = FloatArray(3)

        for (y in 2 until maxYPixel - 3) {
            val rowOff = y * w
            for (x in 2 until w - 2) {
                val i = rowOff + x
                val p = cleanPixels[i]
                val r = Color.red(p); val g = Color.green(p); val b = Color.blue(p)
                sampleLocalBg(x, y, bgTmp)
                val br = bgTmp[0]; val bg = bgTmp[1]; val bb = bgTmp[2]
                val bl = 0.299f * br + 0.587f * bg + 0.114f * bb

                val dl = abs(lumaArr[i] - bl)
                val drgb = sqrt((r - br) * (r - br) + (g - bg) * (g - bg) + (b - bb) * (b - bb))
                // Natural wood/plywood has a warm (R - B) shift even when brightness matches gray wall or chalk
                val warmShift = abs((r - b) - (br - bb))

                val isInteriorCue = dl >= 20f || drgb >= 26f || warmShift >= 16f
                if (isInteriorCue) {
                    interiorMask[i] = true
                    combinedMask[i] = true
                } else {
                    // Sobel gradient captures crisp 3D facet edges on same-color gray-on-gray volumes
                    val gxE = -lumaArr[i - w - 1] + lumaArr[i - w + 1] -
                        2f * lumaArr[i - 1] + 2f * lumaArr[i + 1] -
                        lumaArr[i + w - 1] + lumaArr[i + w + 1]
                    val gyE = -lumaArr[i - w - 1] - 2f * lumaArr[i - w] - lumaArr[i - w + 1] +
                        lumaArr[i + w - 1] + 2f * lumaArr[i + w] + lumaArr[i + w + 1]
                    val grad = hypot(gxE, gyE) * 0.25f
                    if (grad >= 20f) {
                        combinedMask[i] = true
                    }
                }
            }
        }

        // Step 4: Strong morphological closing (bridges heavy chalk patches & facet transitions) + hole-fill
        val closeR = max(4, (min(w, h) * 0.022f).roundToInt().coerceAtMost(8))
        val closed = erodeSep(dilateSep(combinedMask, w, h, closeR), w, h, closeR)
        val minFeatArea = max(140, (totalPixels * 0.0070f).toInt())
        val maxFeatArea = (totalPixels * 0.26f).toInt()

        val comps = extractComponents(
            mask = closed,
            strongMask = interiorMask,
            pixels = cleanPixels,
            w = w,
            h = h,
            maxYPixel = maxYPixel,
            minArea = minFeatArea,
            maxArea = maxFeatArea,
            fallbackColorInt = Color.parseColor("#D97706"),
            contourEps = 2.8f,
            // Do NOT reject volumes touching left/right/top edges!
            strictBorderFilter = false,
            requireStrongCore = false,
            allowLargerWidth = true
        )

        return comps
            .filter { comp ->
                val fill = comp.area.toFloat() / (comp.bboxW * comp.bboxH).coerceAtLeast(1).toFloat()
                val aspect = max(comp.bboxW, comp.bboxH).toFloat() / min(comp.bboxW, comp.bboxH).coerceAtLeast(1).toFloat()
                // Reject thin plywood panel seams & crash pads
                fill >= 0.25f && aspect <= 4.5f &&
                    !(comp.cy > maxYPixel - 8 && comp.bboxW > w * 0.42f) &&
                    comp.strongRatio >= 0.22f
            }
            .sortedByDescending { it.area }
            .take(12)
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

    private fun estimateWallBackgroundRgb(img: ScaledImage, matTopY: Float?): Triple<Int, Int, Int> {
        val w = img.width
        val h = img.height
        val yStart = (h * 0.08f).toInt()
        val yEnd = ((matTopY ?: 0.88f) * h).toInt().coerceIn(yStart + 10, h)
        val xStart = (w * 0.08f).toInt()
        val xEnd = (w * 0.92f).toInt()
        val hsv = FloatArray(3)
        val step = max(2, min(w, h) / 140)

        val rs = ArrayList<Int>(2048)
        val gs = ArrayList<Int>(2048)
        val bs = ArrayList<Int>(2048)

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
        for (y in 4 until maxYPixel - 4) {
            val rowOff = y * w
            for (x in 4 until w - 4) {
                val i = rowOff + x
                val p = img.pixels[i]
                if (classifyPixelTier(p, hsv) != null) continue
                val l = luma(Color.red(p), Color.green(p), Color.blue(p))
                if (l < 52f && bgLuma - l > 46f) darkMask[i] = true
                if (l > 224f && l - bgLuma > 46f) brightMask[i] = true
            }
        }

        val minArea = max(14, (totalPixels * 0.000042f).toInt())
        val maxArea = (totalPixels * 0.0085f).toInt()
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
                maxYPixel = maxYPixel,
                minArea = minArea,
                maxArea = maxArea,
                fallbackColorInt = Color.parseColor(hex),
                contourEps = 1.4f,
                strictBorderFilter = true,
                requireStrongCore = false
            )
            for (c in comps.take(30)) {
                val nx = (c.cx / w.toFloat()).coerceIn(0.02f, 0.98f)
                val ny = (c.cy / h.toFloat()).coerceIn(0.02f, 0.98f)
                if (existingChromatic.none { hypot(it.x - nx, it.y - ny) < 0.020f }) {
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
     * High-resolution Magic Wand:
     * - For holds: chalk-tolerant flood fill at 640px
     * - For features (featureMode = true): inpaints holds bolted on top so tapping a volume
     *   sweeps across the entire volume cleanly!
     */
    fun detectHoldAtPoint(
        bitmap: Bitmap,
        normX: Float,
        normY: Float,
        nextStepOrder: Int,
        featureMode: Boolean = false
    ): Hold? {
        val rawImg = prepareScaledImage(bitmap, maxDim = if (featureMode) 360 else 640)
        val img = if (featureMode) {
            ScaledImage(rawImg.width, rawImg.height, inpaintPlasticHolds(rawImg))
        } else {
            rawImg
        }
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

        val radFraction = if (featureMode) 0.30f else 0.14f
        val maxRad = (min(w, h) * radFraction).roundToInt().coerceIn(26, if (featureMode) 115 else 88)
        val winMinX = (seedX - maxRad).coerceAtLeast(0)
        val winMaxX = (seedX + maxRad).coerceAtMost(w - 1)
        val winMinY = (seedY - maxRad).coerceAtLeast(0)
        val winMaxY = (seedY + maxRad).coerceAtMost(h - 1)
        val winW = winMaxX - winMinX + 1
        val winH = winMaxY - winMinY + 1

        val isChromatic = !featureMode && seedHsv[1] >= 0.20f && seedHsv[2] >= 0.14f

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

        val morphRad = if (featureMode) 3 else 1
        val smoothed = fillHoles(erodeSep(dilateSep(flood.mask, winW, winH, morphRad), winW, winH, morphRad), winW, winH)
        val rawPts = traceOuterContour(smoothed, winW, winH)
        if (rawPts.size < 4) return null

        val simplified = rdpClosed(rawPts, eps = if (featureMode) 2.5f else 1.3f)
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
        val maxAllowed = (winTotal * if (featureMode) 0.62f else 0.48f).toInt()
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

        val hueTol = if (tight) 16f else 25f
        val satTol = if (tight) 0.30f else 0.46f
        val valTol = if (tight) 0.34f else 0.50f
        val rgbChromaticTol = if (tight) 38f else 58f
        val rgbAchromaticTol = when {
            featureMode && !tight -> 46f
            featureMode && tight -> 28f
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
        val strongRatio: Float,
        val contour: List<NormPoint>
    )

    private fun extractComponents(
        mask: BooleanArray,
        strongMask: BooleanArray,
        pixels: IntArray,
        w: Int,
        h: Int,
        maxYPixel: Int,
        minArea: Int,
        maxArea: Int,
        fallbackColorInt: Int,
        contourEps: Float = 1.4f,
        strictBorderFilter: Boolean = true,
        requireStrongCore: Boolean = true,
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
            var strongCount = 0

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

                if (strongMask[curr]) {
                    val p = pixels[curr]
                    sumR += Color.red(p); sumG += Color.green(p); sumB += Color.blue(p)
                    strongCount++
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

            val strongRatio = strongCount.toFloat() / area.toFloat()
            // Chalk-friendly hysteresis: allows holds mostly covered in white chalk as long as a vivid rim exists
            if (requireStrongCore && strongCount < max(4, (area * 0.09f).toInt())) continue

            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            val cx = sumX.toFloat() / area.toFloat()
            val cy = sumY.toFloat() / area.toFloat()
            val aspect = max(bw, bh).toFloat() / min(bw, bh).coerceAtLeast(1).toFloat()
            val fillRatio = area.toFloat() / (bw * bh).coerceAtLeast(1).toFloat()

            if (strictBorderFilter) {
                val touchesFrameEdge = minX <= 2 || maxX >= w - 3 || minY <= 2 || maxY >= maxYPixel - 3
                if (touchesFrameEdge) continue

                val inOuterMargin = cx < w * 0.032f || cx > w * 0.968f || cy < h * 0.025f
                if (inOuterMargin && (aspect > 2.2f || fillRatio < 0.45f)) continue
            }

            val maxDimFrac = if (allowLargerWidth) 0.65f else 0.44f
            if (bw > w * maxDimFrac || bh > h * maxDimFrac) continue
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
            val normContour = simplified.map { (vx, vy) ->
                val gx = (minX - pad + vx).toFloat()
                val gy = (minY - pad + vy).toFloat()
                NormPoint(
                    x = (gx / w.toFloat()).coerceIn(0.002f, 0.998f),
                    y = (gy / h.toFloat()).coerceIn(0.002f, 0.998f)
                )
            }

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
                    strongRatio = strongRatio,
                    contour = normContour
                )
            )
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
            var count = 0
            var winSize = 0
            val initEnd = min(radius, w - 1)
            for (x in 0..initEnd) {
                winSize++
                if (src[row + x]) count++
            }
            for (x in 0 until w) {
                if (count == winSize) tmp[row + x] = true
                val addIdx = x + radius + 1
                if (addIdx < w) {
                    winSize++
                    if (src[row + addIdx]) count++
                }
                val remIdx = x - radius
                if (remIdx >= 0) {
                    winSize--
                    if (src[row + remIdx]) count--
                }
            }
        }
        val out = BooleanArray(w * h)
        for (x in 0 until w) {
            var count = 0
            var winSize = 0
            val initEnd = min(radius, h - 1)
            for (y in 0..initEnd) {
                winSize++
                if (tmp[y * w + x]) count++
            }
            for (y in 0 until h) {
                if (count == winSize) out[y * w + x] = true
                val addY = y + radius + 1
                if (addY < h) {
                    winSize++
                    if (tmp[addY * w + x]) count++
                }
                val remY = y - radius
                if (remY >= 0) {
                    winSize--
                    if (tmp[remY * w + x]) count--
                }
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
