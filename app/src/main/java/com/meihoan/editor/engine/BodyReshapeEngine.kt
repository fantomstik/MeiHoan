package com.meihoan.editor.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PointF
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class BodyAdjustments(
    val waist: Float = 0f,  // 0..1
    val chest: Float = 0f,  // 0..1
    val hips: Float = 0f,   // 0..1
    val arms: Float = 0f,   // 0..1
    val legs: Float = 0f    // 0..1
) {
    fun hasAny(): Boolean = waist > 0.01f || chest > 0.01f || hips > 0.01f || arms > 0.01f || legs > 0.01f
}

/**
 * Automatic pose-guided body reshaping engine with Background Lock (Khóa nền).
 * Uses ML Kit Pose landmarks (shoulders, elbows, hips, knees, ankles) so the user never has to
 * manually drag dots, and shapes contours directionally instead of balloon-bloating.
 */
object BodyReshapeEngine {

    /**
     * Applies all active body proportion sliders automatically to all selected people.
     */
    fun applyAutoBodyAdjustments(
        src: Bitmap,
        selectedPeople: List<DetectedPerson>,
        adj: BodyAdjustments,
        personMask: FloatArray?,
        backgroundLock: Boolean
    ): Bitmap {
        var current = src.copy(Bitmap.Config.ARGB_8888, true)
        if (!adj.hasAny() || selectedPeople.isEmpty()) return current

        for (person in selectedPeople) {
            // 1. Waist slimming (Eo thon)
            if (adj.waist > 0.01f) {
                val wc = person.waistCenter
                val next = applyWaistSlim(
                    current,
                    wc.x,
                    wc.y,
                    person.shoulderWidth * 0.72f,
                    person.torsoHeight * 0.42f,
                    adj.waist,
                    personMask,
                    backgroundLock
                )
                current.recycle()
                current = next
            }

            // 2. Natural upper-torso / chest contour shaping (NOT balloon bloat)
            if (adj.chest > 0.01f) {
                val next = applyNaturalChestContour(
                    current,
                    person,
                    adj.chest,
                    personMask,
                    backgroundLock
                )
                current.recycle()
                current = next
            }

            // 3. Hip / glute curve enhancement (Vòng 3 / Mông)
            if (adj.hips > 0.01f) {
                val next = applyNaturalHipCurve(
                    current,
                    person,
                    adj.hips,
                    personMask,
                    backgroundLock
                )
                current.recycle()
                current = next
            }

            // 4. Upper-arm slimming along shoulder->elbow segments (Bắp tay)
            if (adj.arms > 0.01f) {
                val next = applyAutoArmSlim(
                    current,
                    person,
                    adj.arms,
                    personMask,
                    backgroundLock
                )
                current.recycle()
                current = next
            }
        }

        // 5. Leg lengthening (Kéo dài chân) based on average hip-to-ankle band of selected people
        if (adj.legs > 0.01f) {
            val h = current.height.toFloat()
            val avgHipY = selectedPeople.map { it.hipCenter.y }.average().toFloat()
            val avgAnkleY = selectedPeople.map { (it.leftAnkle.y + it.rightAnkle.y) * 0.5f }.average().toFloat()
            val topR = ((avgHipY + h * 0.03f) / h).coerceIn(0.38f, 0.76f)
            val botR = (avgAnkleY / h).coerceIn(topR + 0.14f, 0.96f)
            val next = applyLegLengthen(current, topR, botR, adj.legs)
            current.recycle()
            current = next
        }

        return current
    }

    /**
     * Anisotropic natural chest contour: combines subtle lateral/lower-curve fullness with
     * gentle central depth shading so the silhouette reads naturally instead of inflating like a sphere.
     */
    private fun applyNaturalChestContour(
        src: Bitmap,
        person: DetectedPerson,
        intensity: Float,
        personMask: FloatArray?,
        backgroundLock: Boolean
    ): Bitmap {
        val w = src.width
        val h = src.height
        val sW = person.shoulderWidth
        val tH = person.torsoHeight
        val center = person.chestCenter

        val leftCx = center.x - sW * 0.21f
        val rightCx = center.x + sW * 0.21f
        val cy = center.y
        val rx = (sW * 0.27f).coerceAtLeast(24f)
        val ry = (tH * 0.24f).coerceAtLeast(24f)

        val minX = max(0, (leftCx - rx - 4).toInt())
        val maxX = min(w - 1, (rightCx + rx + 4).toInt())
        val minY = max(0, (cy - ry - 4).toInt())
        val maxY = min(h - 1, (cy + ry + 4).toInt())

        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val srcPx = IntArray(w * h)
        src.getPixels(srcPx, 0, w, 0, 0, w, h)
        val outPx = srcPx.clone()

        val amtX = 0.24f * intensity.coerceIn(0f, 1f)
        val amtY = 0.17f * intensity.coerceIn(0f, 1f)
        val shadeStrength = 0.14f * intensity.coerceIn(0f, 1f)

        for (y in minY..maxY) {
            val rowOff = y * w
            val ny = (y - cy) / ry
            if (abs(ny) >= 1f) continue
            val ny2 = ny * ny

            for (x in minX..maxX) {
                val maskW = if (backgroundLock && personMask != null) {
                    ((personMask[rowOff + x] - 0.15f) / 0.50f).coerceIn(0f, 1f)
                } else 1f
                if (maskW <= 0.001f) continue

                val nxL = (x - leftCx) / rx
                val nxR = (x - rightCx) / rx
                val r2L = nxL * nxL + ny2
                val r2R = nxR * nxR + ny2

                var sx = x.toFloat()
                var sy = y.toFloat()
                var touched = false

                // Slight anisotropic expansion favoring natural outer & lower contour rather than uniform balloon
                val lowerBias = (1f + 0.25f * ny.coerceIn(-0.4f, 0.8f))
                if (r2L < 1f) {
                    val f = (1f - r2L) * (1f - r2L) * maskW * lowerBias
                    sx -= (x - leftCx) * amtX * f
                    sy -= (y - cy) * amtY * f
                    touched = true
                }
                if (r2R < 1f) {
                    val f = (1f - r2R) * (1f - r2R) * maskW * lowerBias
                    sx -= (x - rightCx) * amtX * f
                    sy -= (y - cy) * amtY * f
                    touched = true
                }

                if (!touched) continue
                var c = sampleBilinear(srcPx, w, h, sx.coerceIn(0f, (w - 1).toFloat()), sy.coerceIn(0f, (h - 1).toFloat()))

                // Subtle natural depth shading at the central valley & under-curve for 3D realism
                val centerDx = abs(x - center.x) / (sW * 0.11f).coerceAtLeast(10f)
                val centerDy = abs(y - (cy + ry * 0.08f)) / (ry * 0.65f)
                val valley = ((1f - centerDx * centerDx).coerceIn(0f, 1f)) * ((1f - centerDy * centerDy).coerceIn(0f, 1f))
                if (valley > 0.01f) {
                    val darken = 1f - shadeStrength * valley * maskW
                    c = Color.argb(
                        Color.alpha(c),
                        (Color.red(c) * darken).toInt().coerceIn(0, 255),
                        (Color.green(c) * darken).toInt().coerceIn(0, 255),
                        (Color.blue(c) * darken).toInt().coerceIn(0, 255)
                    )
                }

                outPx[rowOff + x] = c
            }
        }

        out.setPixels(outPx, 0, w, 0, 0, w, h)
        return out
    }

    /**
     * Natural hip curve enhancement anchored at leftHip & rightHip landmarks.
     */
    private fun applyNaturalHipCurve(
        src: Bitmap,
        person: DetectedPerson,
        intensity: Float,
        personMask: FloatArray?,
        backgroundLock: Boolean
    ): Bitmap {
        val rx = (person.shoulderWidth * 0.36f).coerceAtLeast(28f)
        val ry = (person.torsoHeight * 0.34f).coerceAtLeast(28f)
        val amt = 0.28f * intensity.coerceIn(0f, 1f)

        val s1 = applyRadialWarp(
            src,
            person.leftHip.x - rx * 0.15f,
            person.leftHip.y + ry * 0.12f,
            rx,
            ry,
            amt,
            personMask,
            backgroundLock
        )
        val s2 = applyRadialWarp(
            s1,
            person.rightHip.x + rx * 0.15f,
            person.rightHip.y + ry * 0.12f,
            rx,
            ry,
            amt,
            personMask,
            backgroundLock
        )
        s1.recycle()
        return s2
    }

    /**
     * Automatic upper-arm slimming targeting midpoints of left & right shoulder-to-elbow segments.
     */
    private fun applyAutoArmSlim(
        src: Bitmap,
        person: DetectedPerson,
        intensity: Float,
        personMask: FloatArray?,
        backgroundLock: Boolean
    ): Bitmap {
        val r = (person.shoulderWidth * 0.22f).coerceAtLeast(22f)
        val amt = -0.26f * intensity.coerceIn(0f, 1f)

        val leftArmMidX = person.leftShoulder.x * 0.55f + person.leftElbow.x * 0.45f
        val leftArmMidY = person.leftShoulder.y * 0.55f + person.leftElbow.y * 0.45f
        val rightArmMidX = person.rightShoulder.x * 0.55f + person.rightElbow.x * 0.45f
        val rightArmMidY = person.rightShoulder.y * 0.55f + person.rightElbow.y * 0.45f

        val s1 = applyRadialWarp(src, leftArmMidX, leftArmMidY, r, r * 1.35f, amt, personMask, backgroundLock)
        val s2 = applyRadialWarp(s1, rightArmMidX, rightArmMidY, r, r * 1.35f, amt, personMask, backgroundLock)
        s1.recycle()
        return s2
    }

    fun applyPushWarp(
        src: Bitmap,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        radius: Float,
        strength: Float,
        personMask: FloatArray?,
        backgroundLock: Boolean
    ): Bitmap {
        val w = src.width
        val h = src.height
        val dx = (endX - startX) * strength.coerceIn(0.05f, 1.0f)
        val dy = (endY - startY) * strength.coerceIn(0.05f, 1.0f)
        if (hypot(dx.toDouble(), dy.toDouble()) < 0.3) return src.copy(Bitmap.Config.ARGB_8888, true)

        val r = radius.coerceAtLeast(16f)
        val r2 = r * r

        val minX = max(0, (min(startX, endX) - r - 4).toInt())
        val maxX = min(w - 1, (max(startX, endX) + r + 4).toInt())
        val minY = max(0, (min(startY, endY) - r - 4).toInt())
        val maxY = min(h - 1, (max(startY, endY) + r + 4).toInt())

        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val srcPixels = IntArray(w * h)
        src.getPixels(srcPixels, 0, w, 0, 0, w, h)
        val outPixels = srcPixels.clone()

        for (y in minY..maxY) {
            val rowOff = y * w
            val vy = y - endY
            val vy2 = vy * vy
            for (x in minX..maxX) {
                val vx = x - endX
                val dist2 = vx * vx + vy2
                if (dist2 >= r2) continue

                val t = 1f - dist2 / r2
                val falloff = t * t * (3f - 2f * t)

                val maskWeight = if (backgroundLock && personMask != null) {
                    val m = personMask[rowOff + x]
                    ((m - 0.12f) / 0.55f).coerceIn(0f, 1f)
                } else 1f
                if (maskWeight <= 0.001f) continue

                val shift = falloff * maskWeight
                val sx = (x - dx * shift).coerceIn(0f, (w - 1).toFloat())
                val sy = (y - dy * shift).coerceIn(0f, (h - 1).toFloat())
                outPixels[rowOff + x] = sampleBilinear(srcPixels, w, h, sx, sy)
            }
        }

        out.setPixels(outPixels, 0, w, 0, 0, w, h)
        return out
    }

    fun applyRadialWarp(
        src: Bitmap,
        centerX: Float,
        centerY: Float,
        radiusX: Float,
        radiusY: Float,
        amount: Float,
        personMask: FloatArray?,
        backgroundLock: Boolean
    ): Bitmap {
        if (abs(amount) < 0.005f) return src.copy(Bitmap.Config.ARGB_8888, true)
        val w = src.width
        val h = src.height
        val rx = radiusX.coerceAtLeast(20f)
        val ry = radiusY.coerceAtLeast(20f)

        val minX = max(0, (centerX - rx - 2).toInt())
        val maxX = min(w - 1, (centerX + rx + 2).toInt())
        val minY = max(0, (centerY - ry - 2).toInt())
        val maxY = min(h - 1, (centerY + ry + 2).toInt())

        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val srcPixels = IntArray(w * h)
        src.getPixels(srcPixels, 0, w, 0, 0, w, h)
        val outPixels = srcPixels.clone()

        val clampedAmount = amount.coerceIn(-0.45f, 0.45f)

        for (y in minY..maxY) {
            val rowOff = y * w
            val ny = (y - centerY) / ry
            val ny2 = ny * ny
            for (x in minX..maxX) {
                val nx = (x - centerX) / rx
                val r2 = nx * nx + ny2
                if (r2 >= 1f) continue

                val maskWeight = if (backgroundLock && personMask != null) {
                    val m = personMask[rowOff + x]
                    ((m - 0.12f) / 0.55f).coerceIn(0f, 1f)
                } else 1f
                if (maskWeight <= 0.001f) continue

                val falloff = (1f - r2) * (1f - r2)
                val factor = 1f - clampedAmount * falloff * maskWeight
                val sx = (centerX + (x - centerX) * factor).coerceIn(0f, (w - 1).toFloat())
                val sy = (centerY + (y - centerY) * factor).coerceIn(0f, (h - 1).toFloat())
                outPixels[rowOff + x] = sampleBilinear(srcPixels, w, h, sx, sy)
            }
        }

        out.setPixels(outPixels, 0, w, 0, 0, w, h)
        return out
    }

    fun applyWaistSlim(
        src: Bitmap,
        centerX: Float,
        centerY: Float,
        waistWidth: Float,
        waistHeight: Float,
        intensity: Float,
        personMask: FloatArray?,
        backgroundLock: Boolean
    ): Bitmap {
        if (intensity <= 0.01f) return src.copy(Bitmap.Config.ARGB_8888, true)
        val w = src.width
        val h = src.height
        val rx = waistWidth.coerceAtLeast(30f)
        val ry = waistHeight.coerceAtLeast(30f)

        val minX = max(0, (centerX - rx).toInt())
        val maxX = min(w - 1, (centerX + rx).toInt())
        val minY = max(0, (centerY - ry).toInt())
        val maxY = min(h - 1, (centerY + ry).toInt())

        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val srcPixels = IntArray(w * h)
        src.getPixels(srcPixels, 0, w, 0, 0, w, h)
        val outPixels = srcPixels.clone()

        val maxSqueeze = 0.28f * intensity.coerceIn(0f, 1f)

        for (y in minY..maxY) {
            val rowOff = y * w
            val ny = (y - centerY) / ry
            if (abs(ny) >= 1f) continue
            val yWeight = (1f - ny * ny) * (1f - ny * ny)

            for (x in minX..maxX) {
                val nx = (x - centerX) / rx
                if (abs(nx) >= 1f) continue
                val xWeight = (1f - nx * nx)

                val maskWeight = if (backgroundLock && personMask != null) {
                    val m = personMask[rowOff + x]
                    ((m - 0.10f) / 0.50f).coerceIn(0f, 1f)
                } else 1f
                if (maskWeight <= 0.001f) continue

                val squeeze = 1f + maxSqueeze * yWeight * xWeight * maskWeight
                val sx = (centerX + (x - centerX) * squeeze).coerceIn(0f, (w - 1).toFloat())
                outPixels[rowOff + x] = sampleBilinear(srcPixels, w, h, sx, y.toFloat())
            }
        }

        out.setPixels(outPixels, 0, w, 0, 0, w, h)
        return out
    }

    fun applyLegLengthen(
        src: Bitmap,
        topRatio: Float,
        bottomRatio: Float,
        intensity: Float
    ): Bitmap {
        if (intensity <= 0.01f) return src.copy(Bitmap.Config.ARGB_8888, true)
        val w = src.width
        val h = src.height
        val y1 = (h * topRatio.coerceIn(0.30f, 0.78f)).toInt()
        val y2 = (h * bottomRatio.coerceIn(topRatio + 0.12f, 0.98f)).toInt()
        val bandH = (y2 - y1).coerceAtLeast(20)
        val extraH = (bandH * 0.20f * intensity.coerceIn(0f, 1f)).toInt()
        if (extraH <= 0) return src.copy(Bitmap.Config.ARGB_8888, true)

        val newH = h + extraH
        val out = Bitmap.createBitmap(w, newH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        val topPart = Bitmap.createBitmap(src, 0, 0, w, y1)
        canvas.drawBitmap(topPart, 0f, 0f, null)
        topPart.recycle()

        val legBand = Bitmap.createBitmap(src, 0, y1, w, bandH)
        val stretchedLeg = Bitmap.createScaledBitmap(legBand, w, bandH + extraH, true)
        canvas.drawBitmap(stretchedLeg, 0f, y1.toFloat(), null)
        legBand.recycle()
        stretchedLeg.recycle()

        val bottomH = h - y2
        if (bottomH > 0) {
            val bottomPart = Bitmap.createBitmap(src, 0, y2, w, bottomH)
            canvas.drawBitmap(bottomPart, 0f, (y1 + bandH + extraH).toFloat(), null)
            bottomPart.recycle()
        }

        return out
    }

    fun sampleBilinear(pixels: IntArray, w: Int, h: Int, x: Float, y: Float): Int {
        val x0 = x.toInt().coerceIn(0, w - 1)
        val y0 = y.toInt().coerceIn(0, h - 1)
        val x1 = (x0 + 1).coerceAtMost(w - 1)
        val y1 = (y0 + 1).coerceAtMost(h - 1)

        val fx = x - x0
        val fy = y - y0
        val ifx = 1f - fx
        val ify = 1f - fy

        val c00 = pixels[y0 * w + x0]
        val c10 = pixels[y0 * w + x1]
        val c01 = pixels[y1 * w + x0]
        val c11 = pixels[y1 * w + x1]

        val w00 = ifx * ify
        val w10 = fx * ify
        val w01 = ifx * fy
        val w11 = fx * fy

        val a = (Color.alpha(c00) * w00 + Color.alpha(c10) * w10 + Color.alpha(c01) * w01 + Color.alpha(c11) * w11).toInt().coerceIn(0, 255)
        val r = (Color.red(c00) * w00 + Color.red(c10) * w10 + Color.red(c01) * w01 + Color.red(c11) * w11).toInt().coerceIn(0, 255)
        val g = (Color.green(c00) * w00 + Color.green(c10) * w10 + Color.green(c01) * w01 + Color.green(c11) * w11).toInt().coerceIn(0, 255)
        val b = (Color.blue(c00) * w00 + Color.blue(c10) * w10 + Color.blue(c01) * w01 + Color.blue(c11) * w11).toInt().coerceIn(0, 255)

        return Color.argb(a, r, g, b)
    }
}
