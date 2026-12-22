package com.betalab.app.ik

import androidx.compose.ui.geometry.Offset
import com.betalab.app.model.ClimberProfile
import com.betalab.app.model.NormPoint
import com.betalab.app.model.PoseFrame
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

data class LimbSolution(
    val root: Offset,
    val mid: Offset,
    val end: Offset,
    val extensionRatio: Float,
    val isOverstretched: Boolean
)

data class SkeletonSolution(
    val climberHeightPx: Float,
    val headRadiusPx: Float,
    val head: Offset,
    val neck: Offset,
    val leftShoulder: Offset,
    val rightShoulder: Offset,
    val hip: Offset,
    val leftHipJoint: Offset,
    val rightHipJoint: Offset,
    val leftArm: LimbSolution,
    val rightArm: LimbSolution,
    val leftLeg: LimbSolution,
    val rightLeg: LimbSolution,
    val centerOfMass: Offset,
    val maxExtensionRatio: Float,
    val isBalancedOverFeet: Boolean
)

object IkSolver {

    fun lerpPoint(a: NormPoint, b: NormPoint, t: Float): NormPoint {
        val clamped = t.coerceIn(0f, 1f)
        return NormPoint(
            x = a.x + (b.x - a.x) * clamped,
            y = a.y + (b.y - a.y) * clamped
        )
    }

    fun interpolateFrames(frames: List<PoseFrame>, sliderPos: Float): PoseFrame? {
        if (frames.isEmpty()) return null
        if (frames.size == 1) return frames.first()
        val maxIdx = frames.size - 1
        val clamped = sliderPos.coerceIn(0f, maxIdx.toFloat())
        val idxA = clamped.toInt().coerceIn(0, maxIdx)
        val idxB = (idxA + 1).coerceIn(0, maxIdx)
        val t = clamped - idxA
        val a = frames[idxA]
        val b = frames[idxB]
        return PoseFrame(
            id = "interp",
            label = if (t < 0.5f) a.label else b.label,
            hip = lerpPoint(a.hip, b.hip, t),
            leftHand = lerpPoint(a.leftHand, b.leftHand, t),
            rightHand = lerpPoint(a.rightHand, b.rightHand, t),
            leftFoot = lerpPoint(a.leftFoot, b.leftFoot, t),
            rightFoot = lerpPoint(a.rightFoot, b.rightFoot, t)
        )
    }

    fun solveTwoBone(
        root: Offset,
        target: Offset,
        len1: Float,
        len2: Float,
        bendDirection: Float
    ): LimbSolution {
        val dx = target.x - root.x
        val dy = target.y - root.y
        val rawDist = hypot(dx, dy).coerceAtLeast(1f)
        val maxLen = (len1 + len2) * 0.995f
        val minLen = abs(len1 - len2) + 2f
        val dist = rawDist.coerceIn(minLen, maxLen)
        val extensionRatio = rawDist / (len1 + len2).coerceAtLeast(1f)

        val baseAngle = atan2(dy, dx)
        val cosAngle = ((len1 * len1 + dist * dist - len2 * len2) / (2f * len1 * dist))
            .coerceIn(-1f, 1f)
        val jointAngle = acos(cosAngle)

        val midAngle = baseAngle + bendDirection * jointAngle
        val mid = Offset(
            x = root.x + cos(midAngle) * len1,
            y = root.y + sin(midAngle) * len1
        )
        val clampedEnd = Offset(
            x = root.x + (dx / rawDist) * dist,
            y = root.y + (dy / rawDist) * dist
        )

        return LimbSolution(
            root = root,
            mid = mid,
            end = clampedEnd,
            extensionRatio = extensionRatio,
            isOverstretched = extensionRatio > 1.03f
        )
    }

    /**
     * Solves 2-bone analytical IK scaled accurately to the real-world wall height in the photo.
     * - estimatedWallHeightM: real-world vertical height covered by the full photo (meters)
     * - mannequinScale: manual fine-tune multiplier (default 1.0f)
     */
    fun solveSkeleton(
        pose: PoseFrame,
        profile: ClimberProfile,
        canvasWidth: Float,
        canvasHeight: Float,
        estimatedWallHeightM: Float = 4.2f,
        mannequinScale: Float = 1.0f
    ): SkeletonSolution {
        val safeWallM = estimatedWallHeightM.coerceIn(1.8f, 8.0f)
        val climberHeightM = (profile.heightCm / 100f).coerceIn(1.35f, 2.15f)
        val heightFraction = (climberHeightM / safeWallM) * mannequinScale.coerceIn(0.35f, 2.5f)
        val climberHeightPx = (canvasHeight * heightFraction)
            .coerceIn(canvasHeight * 0.14f, canvasHeight * 0.96f)

        val apeFactor = 1f + (profile.apeIndexCm * 0.008f)

        // Realistic human anthropometric ratios relative to total standing height H:
        // head top -> neck (~0.15 H), torso (~0.30 H), thigh (~0.245 H), shin+foot (~0.255 H)
        val torsoLen = climberHeightPx * 0.30f
        val shoulderHalf = climberHeightPx * 0.112f
        val hipHalf = climberHeightPx * 0.076f
        val upperArm = climberHeightPx * 0.175f * apeFactor
        val forearm = climberHeightPx * 0.165f * apeFactor
        val thigh = climberHeightPx * 0.245f
        val shin = climberHeightPx * 0.235f
        val headRadiusPx = (climberHeightPx * 0.056f).coerceIn(7f, 30f)

        val hip = Offset(pose.hip.x * canvasWidth, pose.hip.y * canvasHeight)
        val lhTarget = Offset(pose.leftHand.x * canvasWidth, pose.leftHand.y * canvasHeight)
        val rhTarget = Offset(pose.rightHand.x * canvasWidth, pose.rightHand.y * canvasHeight)
        val lfTarget = Offset(pose.leftFoot.x * canvasWidth, pose.leftFoot.y * canvasHeight)
        val rfTarget = Offset(pose.rightFoot.x * canvasWidth, pose.rightFoot.y * canvasHeight)

        val handsMidX = (lhTarget.x + rhTarget.x) * 0.5f
        val leanX = ((handsMidX - hip.x) * 0.22f).coerceIn(-torsoLen * 0.45f, torsoLen * 0.45f)
        val neck = Offset(hip.x + leanX, hip.y - torsoLen)
        val head = Offset(neck.x + leanX * 0.16f, neck.y - headRadiusPx * 1.45f)

        val leftShoulder = Offset(neck.x - shoulderHalf, neck.y + climberHeightPx * 0.018f)
        val rightShoulder = Offset(neck.x + shoulderHalf, neck.y + climberHeightPx * 0.018f)
        val leftHipJoint = Offset(hip.x - hipHalf, hip.y)
        val rightHipJoint = Offset(hip.x + hipHalf, hip.y)

        val leftArm = solveTwoBone(leftShoulder, lhTarget, upperArm, forearm, bendDirection = -1f)
        val rightArm = solveTwoBone(rightShoulder, rhTarget, upperArm, forearm, bendDirection = 1f)
        val leftLeg = solveTwoBone(leftHipJoint, lfTarget, thigh, shin, bendDirection = 1f)
        val rightLeg = solveTwoBone(rightHipJoint, rfTarget, thigh, shin, bendDirection = -1f)

        val torsoCenter = Offset((hip.x + neck.x) * 0.5f, (hip.y + neck.y) * 0.5f)
        val comX = torsoCenter.x * 0.52f +
            head.x * 0.08f +
            (leftArm.mid.x + rightArm.mid.x) * 0.05f +
            (leftLeg.mid.x + rightLeg.mid.x) * 0.15f
        val comY = torsoCenter.y * 0.52f +
            head.y * 0.08f +
            (leftArm.mid.y + rightArm.mid.y) * 0.05f +
            (leftLeg.mid.y + rightLeg.mid.y) * 0.15f
        val com = Offset(comX, comY)

        val footPad = climberHeightPx * 0.08f
        val minFootX = minOf(leftLeg.end.x, rightLeg.end.x) - footPad
        val maxFootX = maxOf(leftLeg.end.x, rightLeg.end.x) + footPad
        val isBalanced = com.x in minFootX..maxFootX

        val maxExt = maxOf(
            leftArm.extensionRatio,
            rightArm.extensionRatio,
            leftLeg.extensionRatio,
            rightLeg.extensionRatio
        )

        return SkeletonSolution(
            climberHeightPx = climberHeightPx,
            headRadiusPx = headRadiusPx,
            head = head,
            neck = neck,
            leftShoulder = leftShoulder,
            rightShoulder = rightShoulder,
            hip = hip,
            leftHipJoint = leftHipJoint,
            rightHipJoint = rightHipJoint,
            leftArm = leftArm,
            rightArm = rightArm,
            leftLeg = leftLeg,
            rightLeg = rightLeg,
            centerOfMass = com,
            maxExtensionRatio = maxExt,
            isBalancedOverFeet = isBalanced
        )
    }
}
