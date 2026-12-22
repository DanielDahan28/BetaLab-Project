package com.betalab.app.vision

import android.graphics.Bitmap
import android.graphics.Color
import com.betalab.app.model.DetectedRouteCandidate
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
 * On-device climbing route & real-shape hold detector in pure Kotlin.
 * - Multi-route detection by HSV color families (Red, Orange, Yellow, Green, Blue, Purple, Pink)
 * - Crash-pad / wall-panel rejection & morphological closing + hole filling for magnesium chalk
 * - Exact outer contour tracing + Ramer-Douglas-Peucker simplification
 * - Magic-wand local segmentation with two-pass adaptive tolerance & wall-leak guard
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

    private fun prepareScaledImage(bitmap: Bitmap, maxDim: Int = 360): ScaledImage {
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

    private fun classifyPixel(pixel: Int, hsv: FloatArray): ColorFamily? {
        val r = Color.red(pixel)
        val g = Color.green(pixel)
        val b = Color.blue(pixel)
        Color.RGBToHSV(r, g, b, hsv)
        val hue = hsv[0]   // 0..360
        val sat = hsv[1]   // 0..1
        val valB = hsv[2]  // 0..1

        if (valB < 0.16f || sat < 0.28f) return null

        return when {
            (hue < 13f || hue >= 342f) && sat >= 0.36f && valB >= 0.20f -> ColorFamily.RED
            // Plywood walls often live around hue 18..48 with low-medium saturation -> require higher sat
            hue in 13f..36f && sat >= 0.50f && valB >= 0.30f -> ColorFamily.ORANGE
            hue in 36f..68f && sat >= 0.45f && valB >= 0.42f -> ColorFamily.YELLOW
            hue in 68f..164f && sat >= 0.30f && valB >= 0.18f -> ColorFamily.GREEN
            hue in 164f..255f && sat >= 0.32f && valB >= 0.18f -> ColorFamily.BLUE
            hue in 255f..305f && sat >= 0.28f && valB >= 0.18f -> ColorFamily.PURPLE
            hue in 305f..342f && sat >= 0.28f && valB >= 0.28f -> ColorFamily.PINK
            else -> null
        }
    }

    fun detectRoutes(bitmap: Bitmap): List<DetectedRouteCandidate> {
        val img = prepareScaledImage(bitmap, maxDim = 340)
        val w = img.width
        val h = img.height
        val totalPixels = w * h
        val hsv = FloatArray(3)

        val familyMasks = ColorFamily.entries.associateWith { BooleanArray(totalPixels) }
        val familyCounts = ColorFamily.entries.associateWith { 0 }.toMutableMap()

        for (i in 0 until totalPixels) {
            val fam = classifyPixel(img.pixels[i], hsv) ?: continue
            familyMasks[fam]!![i] = true
            familyCounts[fam] = (familyCounts[fam] ?: 0) + 1
        }

        val minFamilyPixels = max(60, (totalPixels * 0.0018f).toInt())
        val minHoldArea = max(24, (totalPixels * 0.00038f).toInt())
        val maxHoldArea = (totalPixels * 0.14f).toInt()

        val candidates = mutableListOf<DetectedRouteCandidate>()

        for (family in ColorFamily.entries) {
            if ((familyCounts[family] ?: 0) < minFamilyPixels) continue
            val rawMask = familyMasks[family]!!
            val fallbackColorInt = Color.parseColor(family.fallbackHex)

            // Morphological Closing (dilate radius 2 -> erode radius 2) bridges chalk patches
            val closed = erode(dilate(rawMask, w, h, radius = 2), w, h, radius = 2)

            val components = extractComponents(
                mask = closed,
                rawMask = rawMask,
                pixels = img.pixels,
                w = w,
                h = h,
                minArea = minHoldArea,
                maxArea = maxHoldArea,
                fallbackColorInt = fallbackColorInt
            )

            if (components.size < 2) continue

            // Sort holds bottom-to-top (largest Y first) for natural climbing progression
            val sortedComps = components
                .sortedByDescending { it.cy }
                .take(22)

            var sumR = 0L
            var sumG = 0L
            var sumB = 0L
            for (c in sortedComps) {
                sumR += c.avgR
                sumG += c.avgG
                sumB += c.avgB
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
                    contour = comp.contour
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
     * Magic Wand: segments a single hold at a normalized tap coordinate (normX, normY)
     * with two-pass adaptive tolerance and wall-leak protection (returns null if tap leaked onto empty wall).
     */
    fun detectHoldAtPoint(
        bitmap: Bitmap,
        normX: Float,
        normY: Float,
        nextStepOrder: Int
    ): Hold? {
        val img = prepareScaledImage(bitmap, maxDim = 360)
        val w = img.width
        val h = img.height
        val seedX = (normX * w).roundToInt().coerceIn(0, w - 1)
        val seedY = (normY * h).roundToInt().coerceAtLeast(0).coerceAtMost(h - 1)

        var sr = 0L
        var sg = 0L
        var sb = 0L
        var sc = 0
        for (dy in -1..1) {
            for (dx in -1..1) {
                val px = (seedX + dx).coerceIn(0, w - 1)
                val py = (seedY + dy).coerceIn(0, h - 1)
                val p = img.pixels[py * w + px]
                sr += Color.red(p)
                sg += Color.green(p)
                sb += Color.blue(p)
                sc++
            }
        }
        val seedR = (sr / sc).toInt()
        val seedG = (sg / sc).toInt()
        val seedB = (sb / sc).toInt()
        val seedHsv = FloatArray(3)
        Color.RGBToHSV(seedR, seedG, seedB, seedHsv)

        val maxRad = (min(w, h) * 0.16f).roundToInt().coerceIn(22, 62)
        val winMinX = (seedX - maxRad).coerceAtLeast(0)
        val winMaxX = (seedX + maxRad).coerceAtMost(w - 1)
        val winMinY = (seedY - maxRad).coerceAtLeast(0)
        val winMaxY = (seedY + maxRad).coerceAtMost(h - 1)
        val winW = winMaxX - winMinX + 1
        val winH = winMaxY - winMinY + 1

        val isChromatic = seedHsv[1] >= 0.24f && seedHsv[2] >= 0.16f

        // Pass 1: standard tolerance; if it leaks into background wall, Pass 2 retries with tight tolerance
        val flood = runLocalFlood(
            img = img,
            winMinX = winMinX,
            winMinY = winMinY,
            winW = winW,
            winH = winH,
            startLx = seedX - winMinX,
            startLy = seedY - winMinY,
            seedR = seedR,
            seedG = seedG,
            seedB = seedB,
            seedHsv = seedHsv,
            isChromatic = isChromatic,
            tight = false
        ) ?: runLocalFlood(
            img = img,
            winMinX = winMinX,
            winMinY = winMinY,
            winW = winW,
            winH = winH,
            startLx = seedX - winMinX,
            startLy = seedY - winMinY,
            seedR = seedR,
            seedG = seedG,
            seedB = seedB,
            seedHsv = seedHsv,
            isChromatic = isChromatic,
            tight = true
        ) ?: return null

        val smoothed = fillHoles(erode(dilate(flood.mask, winW, winH, 1), winW, winH, 1), winW, winH)
        val rawPts = traceOuterContour(smoothed, winW, winH)
        if (rawPts.size < 4) return null

        val simplified = rdpClosed(rawPts, eps = 1.15f)
        val normContour = simplified.map { (lx, ly) ->
            NormPoint(
                x = ((winMinX + lx) / w.toFloat()).coerceIn(0.005f, 0.995f),
                y = ((winMinY + ly) / h.toFloat()).coerceIn(0.005f, 0.995f)
            )
        }

        val cx = ((winMinX + flood.meanLx) / w.toFloat()).coerceIn(0.02f, 0.98f)
        val cy = ((winMinY + flood.meanLy) / h.toFloat()).coerceIn(0.02f, 0.98f)
        val normArea = flood.area.toFloat() / (w * h).toFloat()
        val guessedShape = guessShapeFromBlob(flood.bboxW, flood.bboxH, normArea)
        val hex = rgbToHex(seedR, seedG, seedB)

        return Hold(
            id = "wand_${UUID.randomUUID().toString().take(6)}",
            x = cx,
            y = cy,
            role = HoldRole.HAND,
            shape = guessedShape,
            colorHex = hex,
            rotationDeg = 0f,
            scale = 1.0f,
            stepOrder = nextStepOrder,
            note = "",
            contour = normContour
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
        tight: Boolean
    ): FloodResult? {
        val winTotal = winW * winH
        val maxAllowed = (winTotal * 0.48f).toInt()
        val localMask = BooleanArray(winTotal)
        val visited = BooleanArray(winTotal)
        val queue = ArrayDeque<Int>()
        val startIdx = startLy * winW + startLx
        visited[startIdx] = true
        localMask[startIdx] = true
        queue.add(startIdx)

        val tmpHsv = FloatArray(3)
        var area = 0
        var sumLx = 0L
        var sumLy = 0L
        var minLx = winW
        var maxLx = 0
        var minLy = winH
        var maxLy = 0
        var hitLeft = false
        var hitRight = false
        var hitTop = false
        var hitBottom = false

        val hueTol = if (tight) 15f else 23f
        val satTol = if (tight) 0.28f else 0.40f
        val valTol = if (tight) 0.30f else 0.44f
        val rgbChromaticTol = if (tight) 36f else 54f
        val rgbAchromaticTol = if (tight) 24f else 38f

        while (queue.isNotEmpty()) {
            val idx = queue.removeFirst()
            area++
            if (area > maxAllowed) {
                // Leaked onto background wall!
                return null
            }
            val lx = idx % winW
            val ly = idx / winW
            sumLx += lx
            sumLy += ly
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
                val pr = Color.red(p)
                val pg = Color.green(p)
                val pb = Color.blue(p)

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

        if (area < 12) return null

        // If the region touched 3+ edges of the search window, it leaked into the wall background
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
        fallbackColorInt: Int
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

            var minX = w
            var maxX = 0
            var minY = h
            var maxY = 0
            var sumX = 0L
            var sumY = 0L
            var sumR = 0L
            var sumG = 0L
            var sumB = 0L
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
                sumX += x
                sumY += y

                if (rawMask[curr]) {
                    val p = pixels[curr]
                    sumR += Color.red(p)
                    sumG += Color.green(p)
                    sumB += Color.blue(p)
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

            // Reject gym crash pads / floor mats touching bottom edge or giant wall panels
            val touchesBottom = maxY >= h - 3
            if (touchesBottom && bw > w * 0.42f) continue
            if (bw > w * 0.55f || bh > h * 0.55f) continue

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

            val simplified = rdpClosed(rawContour, eps = 1.2f)
            val normContour = simplified.map { (vx, vy) ->
                val gx = (minX - pad + vx).toFloat()
                val gy = (minY - pad + vy).toFloat()
                NormPoint(
                    x = (gx / w.toFloat()).coerceIn(0.002f, 0.998f),
                    y = (gy / h.toFloat()).coerceIn(0.002f, 0.998f)
                )
            }

            val avgR: Int
            val avgG: Int
            val avgB: Int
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
                    for (nx in x0..x1) {
                        out[row + nx] = true
                    }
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
                        if (!src[row + nx]) {
                            allSet = false
                            break@outer
                        }
                    }
                }
                if (allSet) out[y * w + x] = true
            }
        }
        return out
    }

    private fun fillHoles(grid: BooleanArray, w: Int, h: Int): BooleanArray {
        val pw = w + 2
        val ph = h + 2
        val ext = BooleanArray(pw * ph)
        for (y in 0 until h) {
            val srcRow = y * w
            val dstRow = (y + 1) * pw + 1
            for (x in 0 until w) {
                if (grid[srcRow + x]) ext[dstRow + x] = true
            }
        }
        val visited = BooleanArray(pw * ph)
        val q = ArrayDeque<Int>()
        visited[0] = true
        q.add(0)
        while (q.isNotEmpty()) {
            val idx = q.removeFirst()
            val cx = idx % pw
            val cy = idx / pw
            if (cx + 1 < pw && !visited[idx + 1] && !ext[idx + 1]) {
                visited[idx + 1] = true; q.add(idx + 1)
            }
            if (cx - 1 >= 0 && !visited[idx - 1] && !ext[idx - 1]) {
                visited[idx - 1] = true; q.add(idx - 1)
            }
            if (cy + 1 < ph && !visited[idx + pw] && !ext[idx + pw]) {
                visited[idx + pw] = true; q.add(idx + pw)
            }
            if (cy - 1 >= 0 && !visited[idx - pw] && !ext[idx - pw]) {
                visited[idx - pw] = true; q.add(idx - pw)
            }
        }
        val out = BooleanArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                if (!visited[(y + 1) * pw + (x + 1)]) {
                    out[y * w + x] = true
                }
            }
        }
        return out
    }

    private fun traceOuterContour(grid: BooleanArray, w: Int, h: Int): List<Pair<Int, Int>> {
        fun isFilled(x: Int, y: Int): Boolean = x in 0 until w && y in 0 until h && grid[y * w + x]

        var startX = -1
        var startY = -1
        outer@ for (y in 0 until h) {
            for (x in 0 until w) {
                if (isFilled(x, y)) {
                    startX = x
                    startY = y
                    break@outer
                }
            }
        }
        if (startX < 0) return emptyList()

        val dx = intArrayOf(1, 0, -1, 0)
        val dy = intArrayOf(0, 1, 0, -1)
        var vx = startX
        var vy = startY
        var dir = 0
        val pts = ArrayList<Pair<Int, Int>>(64)
        pts.add(vx to vy)
        val maxSteps = (w + 1) * (h + 1) * 4

        for (step in 0 until maxSteps) {
            vx += dx[dir]
            vy += dy[dir]
            if (vx == startX && vy == startY) break
            pts.add(vx to vy)

            val fl: Boolean
            val fr: Boolean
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
        var farIdx = 0
        var maxDistSq = -1
        for (i in 1 until pts.size) {
            val ddx = pts[i].first - p0.first
            val ddy = pts[i].second - p0.second
            val dSq = ddx * ddx + ddy * ddy
            if (dSq > maxDistSq) {
                maxDistSq = dSq
                farIdx = i
            }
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
        val ax = seg.first().first.toFloat()
        val ay = seg.first().second.toFloat()
        val bx = seg.last().first.toFloat()
        val by = seg.last().second.toFloat()
        val abx = bx - ax
        val aby = by - ay
        val denom = hypot(abx, aby)

        var maxD = -1f
        var splitIdx = 0
        for (i in 1 until seg.lastIndex) {
            val px = seg[i].first.toFloat()
            val py = seg[i].second.toFloat()
            val d = if (denom < 1e-4f) {
                hypot(px - ax, py - ay)
            } else {
                abs(abx * (ay - py) - (ax - px) * aby) / denom
            }
            if (d > maxD) {
                maxD = d
                splitIdx = i
            }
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

    private fun hueDistance(h1: Float, h2: Float): Float {
        val d = abs(h1 - h2)
        return min(d, 360f - d)
    }

    private fun rgbDist(r1: Int, g1: Int, b1: Int, r2: Int, g2: Int, b2: Int): Float {
        val dr = (r1 - r2).toFloat()
        val dg = (g1 - g2).toFloat()
        val db = (b1 - b2).toFloat()
        return sqrt(dr * dr + dg * dg + db * db)
    }

    private fun rgbToHex(r: Int, g: Int, b: Int): String {
        return String.format(Locale.US, "#%02X%02X%02X", r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
    }
}
