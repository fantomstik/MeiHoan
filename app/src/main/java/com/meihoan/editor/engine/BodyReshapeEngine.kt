package com.meihoan.editor.engine

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

data class BodyAdjustments(
    val waist: Float = 0f,
    val tummy: Float = 0f,
    val chest: Float = 0f,
    val hips: Float = 0f,
    val shoulders: Float = 0f,
    val swanNeck: Float = 0f,
    val headSmall: Float = 0f,
    val arms: Float = 0f,
    val thighs: Float = 0f,
    val calves: Float = 0f,
    val legs: Float = 0f
) {
    fun hasAny(): Boolean = waist > 0.01f || tummy > 0.01f || chest > 0.01f ||
        hips > 0.01f || shoulders > 0.01f || swanNeck > 0.01f || headSmall > 0.01f ||
        arms > 0.01f || thighs > 0.01f || calves > 0.01f || legs > 0.01f
}

enum class BodyPreset(val id: String, val label: String, val adj: BodyAdjustments) {
    NONE("preset_none", "↺ Gốc 0%", BodyAdjustments()),
    SLINE("preset_sline", "🔥 Dáng S-Line", BodyAdjustments(waist = 0.45f, tummy = 0.35f, chest = 0.30f, hips = 0.38f, thighs = 0.25f)),
    MODEL_LEGS("preset_model", "🦵 Chân dài mẫu", BodyAdjustments(legs = 0.48f, thighs = 0.32f, calves = 0.28f, headSmall = 0.22f, waist = 0.25f)),
    SWAN_SHOULDER("preset_swan", "🦢 Vai vuông cổ thon", BodyAdjustments(shoulders = 0.42f, swanNeck = 0.36f, arms = 0.34f, headSmall = 0.20f)),
    HOURGLASS("preset_hourglass", "⏳ Đồng hồ cát", BodyAdjustments(chest = 0.38f, waist = 0.52f, tummy = 0.36f, hips = 0.46f)),
    SLIM_ALL("preset_slim", "✨ Thon toàn thân", BodyAdjustments(waist = 0.38f, tummy = 0.38f, shoulders = 0.26f, arms = 0.36f, thighs = 0.36f, calves = 0.30f, headSmall = 0.18f))
}

enum class ManualBrushMode(val id: String, val label: String) {
    PUSH("brush_push", "👆 Đẩy Liquify"),
    SLIM("brush_slim", "🤏 Cọ Thu gọn"),
    EXPAND("brush_expand", "🎈 Cọ Làm đầy"),
    RESTORE("brush_restore", "🩹 Khôi phục vùng")
}

/**
 * Automatic pose-guided body reshaping engine with Background Lock (Khóa nền).
 * Uses ML Kit Pose & Face landmarks so contours are shaped anatomically in-place on a single IntArray pair.
 */
object BodyReshapeEngine {

    private fun safeMaskWeight(
        personMask: FloatArray?,
        maskSize: Int,
        totalPx: Int,
        idx: Int,
        backgroundLock: Boolean,
        low: Float = 0.12f,
        span: Float = 0.52f
    ): Float {
        if (!backgroundLock || personMask == null || maskSize == 0 || totalPx <= 0) return 1f
        val m = if (maskSize == totalPx) {
            personMask[idx.coerceIn(0, maskSize - 1)]
        } else {
            personMask[((idx.toLong() * maskSize) / totalPx).toInt().coerceIn(0, maskSize - 1)]
        }
        val safeSpan = if (span > 1e-4f) span else 1e-4f
        return ((m - low) / safeSpan).coerceIn(0f, 1f)
    }

    private fun syncRoi(
        from: IntArray,
        to: IntArray,
        w: Int,
        minX: Int,
        maxX: Int,
        minY: Int,
        maxY: Int
    ) {
        val copyLen = maxX - minX + 1
        if (copyLen <= 0 || minY > maxY) return
        for (y in minY..maxY) {
            val off = y * w + minX
            System.arraycopy(from, off, to, off, copyLen)
        }
    }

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
        if (!adj.hasAny() || selectedPeople.isEmpty()) return src.copy(Bitmap.Config.ARGB_8888, true)

        val w = src.width
        val h = src.height
        val totalPx = w * h
        val maskSize = personMask?.size ?: 0
        val curPx = IntArray(totalPx)
        src.getPixels(curPx, 0, w, 0, 0, w, h)
        val tmpPx = curPx.clone()

        for (person in selectedPeople) {
            // 1. Head small golden-ratio scaling (Đầu nhỏ tỉ lệ vàng)
            if (adj.headSmall > 0.01f) {
                applyHeadSmallInPlace(curPx, tmpPx, w, h, person, adj.headSmall, personMask, maskSize, totalPx, backgroundLock)
            }

            // 2. Swan neck slimming (Cổ thiên nga)
            if (adj.swanNeck > 0.01f) {
                applySwanNeckInPlace(curPx, tmpPx, w, h, person, adj.swanNeck, personMask, maskSize, totalPx, backgroundLock)
            }

            // 3. 90-degree square & slim shoulders (Vai vuông & thon vai)
            if (adj.shoulders > 0.01f) {
                applySquareShouldersInPlace(curPx, tmpPx, w, h, person, adj.shoulders, personMask, maskSize, totalPx, backgroundLock)
            }

            // 4. Natural upper-torso / chest contour shaping (Vòng 1 tự nhiên)
            if (adj.chest > 0.01f) {
                applyNaturalChestInPlace(curPx, tmpPx, w, h, person, adj.chest, personMask, maskSize, totalPx, backgroundLock)
            }

            // 5. Spine-aligned waist slimming protecting center navel/buttons (Eo thon)
            if (adj.waist > 0.01f) {
                applySpineWaistInPlace(curPx, tmpPx, w, h, person, adj.waist, personMask, maskSize, totalPx, backgroundLock)
            }

            // 6. Flat tummy slimming + gentle upward lift (Bụng phẳng)
            if (adj.tummy > 0.01f) {
                applyTummyFlatInPlace(curPx, tmpPx, w, h, person, adj.tummy, personMask, maskSize, totalPx, backgroundLock)
            }

            // 7. Apple hip / glute curve enhancement + subtle lift (Vòng 3 quả táo)
            if (adj.hips > 0.01f) {
                applyNaturalHipsInPlace(curPx, tmpPx, w, h, person, adj.hips, personMask, maskSize, totalPx, backgroundLock)
            }

            // 8. Upper & lower arm slimming along bone normals with torso protection (Bắp tay thon)
            if (adj.arms > 0.01f) {
                val armRadius = (person.shoulderWidth * 0.21f).coerceAtLeast(18f)
                val torsoProtect = person.shoulderWidth * 0.46f
                warpLimbSegmentInPlace(
                    curPx, tmpPx, w, h,
                    person.leftShoulder, person.leftElbow,
                    armRadius, adj.arms,
                    personMask, maskSize, totalPx, backgroundLock,
                    person.shoulderCenter, person.hipCenter, torsoProtect
                )
                warpLimbSegmentInPlace(
                    curPx, tmpPx, w, h,
                    person.leftElbow, person.leftWrist,
                    armRadius * 0.85f, adj.arms * 0.48f,
                    personMask, maskSize, totalPx, backgroundLock,
                    person.shoulderCenter, person.hipCenter, torsoProtect
                )
                warpLimbSegmentInPlace(
                    curPx, tmpPx, w, h,
                    person.rightShoulder, person.rightElbow,
                    armRadius, adj.arms,
                    personMask, maskSize, totalPx, backgroundLock,
                    person.shoulderCenter, person.hipCenter, torsoProtect
                )
                warpLimbSegmentInPlace(
                    curPx, tmpPx, w, h,
                    person.rightElbow, person.rightWrist,
                    armRadius * 0.85f, adj.arms * 0.48f,
                    personMask, maskSize, totalPx, backgroundLock,
                    person.shoulderCenter, person.hipCenter, torsoProtect
                )
            }

            // 9. Thigh slimming (Đùi thon)
            if (adj.thighs > 0.01f) {
                val thighRadius = (person.shoulderWidth * 0.32f).coerceAtLeast(24f)
                warpLimbSegmentInPlace(
                    curPx, tmpPx, w, h,
                    person.leftHip, person.leftKnee,
                    thighRadius, adj.thighs,
                    personMask, maskSize, totalPx, backgroundLock
                )
                warpLimbSegmentInPlace(
                    curPx, tmpPx, w, h,
                    person.rightHip, person.rightKnee,
                    thighRadius, adj.thighs,
                    personMask, maskSize, totalPx, backgroundLock
                )
            }

            // 10. Calf slimming (Bắp chân thon)
            if (adj.calves > 0.01f) {
                val calfRadius = (person.shoulderWidth * 0.23f).coerceAtLeast(18f)
                warpLimbSegmentInPlace(
                    curPx, tmpPx, w, h,
                    person.leftKnee, person.leftAnkle,
                    calfRadius, adj.calves,
                    personMask, maskSize, totalPx, backgroundLock
                )
                warpLimbSegmentInPlace(
                    curPx, tmpPx, w, h,
                    person.rightKnee, person.rightAnkle,
                    calfRadius, adj.calves,
                    personMask, maskSize, totalPx, backgroundLock
                )
            }
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(curPx, 0, w, 0, 0, w, h)

        // 11. Smooth C1 leg lengthening (Kéo dài chân mượt)
        if (adj.legs > 0.01f) {
            val fh = h.toFloat()
            val avgHipY = selectedPeople.map { it.hipCenter.y }.average().toFloat()
            val avgAnkleY = selectedPeople.map { (it.leftAnkle.y + it.rightAnkle.y) * 0.5f }.average().toFloat()
            val topR = ((avgHipY + fh * 0.03f) / fh).coerceIn(0.38f, 0.76f)
            val botR = (avgAnkleY / fh).coerceIn(topR + 0.14f, 0.96f)
            val lengthened = applyLegLengthen(out, topR, botR, adj.legs)
            out.recycle()
            return lengthened
        }

        return out
    }

    private fun spineAxes(person: DetectedPerson): FloatArray {
        val sC = person.shoulderCenter
        val hC = person.hipCenter
        val dx = hC.x - sC.x
        val dy = hC.y - sC.y
        val len = hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(40f)
        val ux = dx / len
        val uy = dy / len
        // Perpendicular pointing screen-right when spine goes downward
        val nx = uy
        val ny = -ux
        return floatArrayOf(ux, uy, nx, ny)
    }

    private fun applySpineWaistInPlace(
        curPx: IntArray,
        tmpPx: IntArray,
        w: Int,
        h: Int,
        person: DetectedPerson,
        intensity: Float,
        personMask: FloatArray?,
        maskSize: Int,
        totalPx: Int,
        backgroundLock: Boolean
    ) {
        val wC = person.waistCenter
        val axes = spineAxes(person)
        val ux = axes[0]; val uy = axes[1]
        val nxAxis = axes[2]; val nyAxis = axes[3]

        val rx = (person.shoulderWidth * 0.72f).coerceAtLeast(30f)
        val ry = (person.torsoHeight * 0.42f).coerceAtLeast(30f)
        val pad = hypot(rx.toDouble(), ry.toDouble()).toFloat() + 4f

        val minX = max(0, (wC.x - pad).toInt())
        val maxX = min(w - 1, (wC.x + pad).toInt())
        val minY = max(0, (wC.y - pad).toInt())
        val maxY = min(h - 1, (wC.y + pad).toInt())
        if (minX > maxX || minY > maxY) return

        syncRoi(curPx, tmpPx, w, minX, maxX, minY, maxY)
        val maxSqueeze = 0.30f * intensity.coerceIn(0f, 1f)
        val maxWf = (w - 1).toFloat()
        val maxHf = (h - 1).toFloat()

        for (y in minY..maxY) {
            val rowOff = y * w
            val dy = y - wC.y
            for (x in minX..maxX) {
                val dx = x - wC.x
                val projAlong = dx * ux + dy * uy
                val projLat = dx * nxAxis + dy * nyAxis
                val ny = projAlong / ry
                val nx = projLat / rx
                if (abs(ny) >= 1f || abs(nx) >= 1f) continue

                val maskW = safeMaskWeight(personMask, maskSize, totalPx, rowOff + x, backgroundLock, low = 0.10f, span = 0.50f)
                if (maskW <= 0.001f) continue

                val yWeight = (1f - ny * ny) * (1f - ny * ny)
                val absNx = abs(nx)
                // Stronger pull along outer waist contour so center navel/buttons stay undistorted
                val latProfile = (0.28f + 0.72f * absNx) * (1f - nx * nx)
                val disp = projLat * maxSqueeze * yWeight * latProfile * maskW
                val sx = (x + nxAxis * disp).coerceIn(0f, maxWf)
                val sy = (y + nyAxis * disp).coerceIn(0f, maxHf)
                tmpPx[rowOff + x] = sampleBilinear(curPx, w, h, sx, sy)
            }
        }

        syncRoi(tmpPx, curPx, w, minX, maxX, minY, maxY)
    }

    private fun applyTummyFlatInPlace(
        curPx: IntArray,
        tmpPx: IntArray,
        w: Int,
        h: Int,
        person: DetectedPerson,
        intensity: Float,
        personMask: FloatArray?,
        maskSize: Int,
        totalPx: Int,
        backgroundLock: Boolean
    ) {
        val sC = person.shoulderCenter
        val hC = person.hipCenter
        val tcX = sC.x * 0.22f + hC.x * 0.78f
        val tcY = sC.y * 0.22f + hC.y * 0.78f
        val axes = spineAxes(person)
        val ux = axes[0]; val uy = axes[1]
        val nxAxis = axes[2]; val nyAxis = axes[3]

        val rx = (person.shoulderWidth * 0.58f).coerceAtLeast(28f)
        val ry = (person.torsoHeight * 0.30f).coerceAtLeast(24f)
        val pad = hypot(rx.toDouble(), ry.toDouble()).toFloat() + 4f

        val minX = max(0, (tcX - pad).toInt())
        val maxX = min(w - 1, (tcX + pad).toInt())
        val minY = max(0, (tcY - pad).toInt())
        val maxY = min(h - 1, (tcY + pad).toInt())
        if (minX > maxX || minY > maxY) return

        syncRoi(curPx, tmpPx, w, minX, maxX, minY, maxY)
        val str = intensity.coerceIn(0f, 1f)
        val latAmt = 0.24f * str
        val liftAmt = ry * 0.14f * str
        val maxWf = (w - 1).toFloat()
        val maxHf = (h - 1).toFloat()

        for (y in minY..maxY) {
            val rowOff = y * w
            val dy = y - tcY
            for (x in minX..maxX) {
                val dx = x - tcX
                val projAlong = dx * ux + dy * uy
                val projLat = dx * nxAxis + dy * nyAxis
                val nx = projLat / rx
                val ny = projAlong / ry
                val r2 = nx * nx + ny * ny
                if (r2 >= 1f) continue

                val maskW = safeMaskWeight(personMask, maskSize, totalPx, rowOff + x, backgroundLock, low = 0.10f, span = 0.50f)
                if (maskW <= 0.001f) continue

                val falloff = (1f - r2) * (1f - r2)
                val latDisp = projLat * latAmt * falloff * maskW
                val liftDisp = liftAmt * falloff * maskW
                val sx = (x + nxAxis * latDisp + ux * liftDisp).coerceIn(0f, maxWf)
                val sy = (y + nyAxis * latDisp + uy * liftDisp).coerceIn(0f, maxHf)
                tmpPx[rowOff + x] = sampleBilinear(curPx, w, h, sx, sy)
            }
        }

        syncRoi(tmpPx, curPx, w, minX, maxX, minY, maxY)
    }

    private fun applyNaturalChestInPlace(
        curPx: IntArray,
        tmpPx: IntArray,
        w: Int,
        h: Int,
        person: DetectedPerson,
        intensity: Float,
        personMask: FloatArray?,
        maskSize: Int,
        totalPx: Int,
        backgroundLock: Boolean
    ) {
        val sW = person.shoulderWidth
        val tH = person.torsoHeight
        val center = person.chestCenter

        val shDx = person.rightShoulder.x - person.leftShoulder.x
        val shDy = person.rightShoulder.y - person.leftShoulder.y
        val shLen = hypot(shDx.toDouble(), shDy.toDouble()).toFloat().coerceAtLeast(40f)
        val tx = shDx / shLen
        val ty = shDy / shLen
        val bx = -ty
        val by = tx

        val halfSpan = sW * 0.21f
        val leftCx = center.x - tx * halfSpan
        val leftCy = center.y - ty * halfSpan
        val rightCx = center.x + tx * halfSpan
        val rightCy = center.y + ty * halfSpan
        val rx = (sW * 0.27f).coerceAtLeast(24f)
        val ry = (tH * 0.24f).coerceAtLeast(24f)
        val pad = hypot(rx.toDouble(), ry.toDouble()).toFloat() + 4f

        val minX = max(0, (min(leftCx, rightCx) - pad).toInt())
        val maxX = min(w - 1, (max(leftCx, rightCx) + pad).toInt())
        val minY = max(0, (min(leftCy, rightCy) - pad).toInt())
        val maxY = min(h - 1, (max(leftCy, rightCy) + pad).toInt())
        if (minX > maxX || minY > maxY) return

        syncRoi(curPx, tmpPx, w, minX, maxX, minY, maxY)

        val str = intensity.coerceIn(0f, 1f)
        val amtX = 0.24f * str
        val amtY = 0.17f * str
        val liftShift = ry * 0.08f * str
        val shadeStrength = 0.14f * str
        val valleyWidth = (sW * 0.11f).coerceAtLeast(10f)
        val maxWf = (w - 1).toFloat()
        val maxHf = (h - 1).toFloat()

        for (y in minY..maxY) {
            val rowOff = y * w
            for (x in minX..maxX) {
                val maskW = safeMaskWeight(personMask, maskSize, totalPx, rowOff + x, backgroundLock, low = 0.15f, span = 0.50f)
                if (maskW <= 0.001f) continue

                val dlx = x - leftCx
                val dly = y - leftCy
                val lx = (dlx * tx + dly * ty) / rx
                val ly = (dlx * bx + dly * by) / ry
                val r2L = lx * lx + ly * ly

                val drx = x - rightCx
                val dry = y - rightCy
                val rxN = (drx * tx + dry * ty) / rx
                val ryN = (drx * bx + dry * by) / ry
                val r2R = rxN * rxN + ryN * ryN

                if (r2L >= 1f && r2R >= 1f) continue

                var sx = x.toFloat()
                var sy = y.toFloat()

                if (r2L < 1f) {
                    val lowerBias = 1f + 0.25f * ly.coerceIn(-0.4f, 0.8f)
                    val baseF = (1f - r2L) * (1f - r2L) * maskW
                    val f = baseF * lowerBias
                    val dLocalX = lx * rx * amtX * f
                    val dLocalY = ly * ry * amtY * f - liftShift * baseF
                    sx -= tx * dLocalX + bx * dLocalY
                    sy -= ty * dLocalX + by * dLocalY
                }
                if (r2R < 1f) {
                    val lowerBias = 1f + 0.25f * ryN.coerceIn(-0.4f, 0.8f)
                    val baseF = (1f - r2R) * (1f - r2R) * maskW
                    val f = baseF * lowerBias
                    val dLocalX = rxN * rx * amtX * f
                    val dLocalY = ryN * ry * amtY * f - liftShift * baseF
                    sx -= tx * dLocalX + bx * dLocalY
                    sy -= ty * dLocalX + by * dLocalY
                }

                var c = sampleBilinear(curPx, w, h, sx.coerceIn(0f, maxWf), sy.coerceIn(0f, maxHf))

                // Subtle central valley depth shading
                val cdx = x - center.x
                val cdy = y - center.y
                val centerDx = abs(cdx * tx + cdy * ty) / valleyWidth
                val centerDy = abs((cdx * bx + cdy * by) - ry * 0.08f) / (ry * 0.65f)
                val valley = (1f - centerDx * centerDx).coerceIn(0f, 1f) * (1f - centerDy * centerDy).coerceIn(0f, 1f)
                if (valley > 0.01f) {
                    val darken = 1f - shadeStrength * valley * maskW
                    c = Color.argb(
                        Color.alpha(c),
                        (Color.red(c) * darken).toInt().coerceIn(0, 255),
                        (Color.green(c) * darken).toInt().coerceIn(0, 255),
                        (Color.blue(c) * darken).toInt().coerceIn(0, 255)
                    )
                }

                tmpPx[rowOff + x] = c
            }
        }

        syncRoi(tmpPx, curPx, w, minX, maxX, minY, maxY)
    }

    private fun applyNaturalHipsInPlace(
        curPx: IntArray,
        tmpPx: IntArray,
        w: Int,
        h: Int,
        person: DetectedPerson,
        intensity: Float,
        personMask: FloatArray?,
        maskSize: Int,
        totalPx: Int,
        backgroundLock: Boolean
    ) {
        val rx = (person.shoulderWidth * 0.36f).coerceAtLeast(28f)
        val ry = (person.torsoHeight * 0.34f).coerceAtLeast(28f)
        val str = intensity.coerceIn(0f, 1f)
        val amt = 0.28f * str
        val liftShift = ry * 0.10f * str

        applyRadialLiftInPlace(
            curPx, tmpPx, w, h,
            person.leftHip.x - rx * 0.15f,
            person.leftHip.y + ry * 0.12f,
            rx, ry, amt, liftShift,
            personMask, maskSize, totalPx, backgroundLock
        )
        applyRadialLiftInPlace(
            curPx, tmpPx, w, h,
            person.rightHip.x + rx * 0.15f,
            person.rightHip.y + ry * 0.12f,
            rx, ry, amt, liftShift,
            personMask, maskSize, totalPx, backgroundLock
        )
    }

    private fun applyRadialLiftInPlace(
        curPx: IntArray,
        tmpPx: IntArray,
        w: Int,
        h: Int,
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float,
        amount: Float,
        liftY: Float,
        personMask: FloatArray?,
        maskSize: Int,
        totalPx: Int,
        backgroundLock: Boolean
    ) {
        val minX = max(0, (cx - rx - 2f).toInt())
        val maxX = min(w - 1, (cx + rx + 2f).toInt())
        val minY = max(0, (cy - ry - 2f).toInt())
        val maxY = min(h - 1, (cy + ry + 2f).toInt())
        if (minX > maxX || minY > maxY) return

        syncRoi(curPx, tmpPx, w, minX, maxX, minY, maxY)
        val clampedAmt = amount.coerceIn(-0.45f, 0.45f)
        val maxWf = (w - 1).toFloat()
        val maxHf = (h - 1).toFloat()

        for (y in minY..maxY) {
            val rowOff = y * w
            val ny = (y - cy) / ry
            val ny2 = ny * ny
            if (ny2 >= 1f) continue
            for (x in minX..maxX) {
                val nx = (x - cx) / rx
                val r2 = nx * nx + ny2
                if (r2 >= 1f) continue

                val maskW = safeMaskWeight(personMask, maskSize, totalPx, rowOff + x, backgroundLock, low = 0.12f, span = 0.55f)
                if (maskW <= 0.001f) continue

                val falloff = (1f - r2) * (1f - r2)
                val factor = 1f - clampedAmt * falloff * maskW
                val sx = (cx + (x - cx) * factor).coerceIn(0f, maxWf)
                val sy = (cy + (y - cy) * factor + liftY * falloff * maskW).coerceIn(0f, maxHf)
                tmpPx[rowOff + x] = sampleBilinear(curPx, w, h, sx, sy)
            }
        }

        syncRoi(tmpPx, curPx, w, minX, maxX, minY, maxY)
    }

    private fun applySquareShouldersInPlace(
        curPx: IntArray,
        tmpPx: IntArray,
        w: Int,
        h: Int,
        person: DetectedPerson,
        intensity: Float,
        personMask: FloatArray?,
        maskSize: Int,
        totalPx: Int,
        backgroundLock: Boolean
    ) {
        val sW = person.shoulderWidth
        val str = intensity.coerceIn(0f, 1f)
        val trapRx = (sW * 0.28f).coerceAtLeast(20f)
        val trapRy = (sW * 0.24f).coerceAtLeast(18f)
        val outerR = (sW * 0.24f).coerceAtLeast(18f)

        val pairs = arrayOf(
            Pair(person.leftShoulder, -1f),
            Pair(person.rightShoulder, 1f)
        )
        for ((shoulder, sideSign) in pairs) {
            // Part A: Lower trapezius slope down & slightly inward for clean 90-degree shoulder line
            val trapX = person.neckCenter.x * 0.45f + shoulder.x * 0.55f
            val trapY = person.neckCenter.y * 0.45f + shoulder.y * 0.55f
            applyEllipticalPushInPlace(
                curPx, tmpPx, w, h,
                trapX, trapY, trapRx, trapRy,
                pushDx = -sideSign * sW * 0.03f * str,
                pushDy = sW * 0.085f * str,
                personMask, maskSize, totalPx, backgroundLock
            )

            // Part B: Gently slim outer deltoid inward
            val outX = shoulder.x + sideSign * sW * 0.05f
            val outY = shoulder.y + sW * 0.04f
            applyEllipticalPushInPlace(
                curPx, tmpPx, w, h,
                outX, outY, outerR, outerR * 1.15f,
                pushDx = -sideSign * sW * 0.09f * str,
                pushDy = 0f,
                personMask, maskSize, totalPx, backgroundLock
            )
        }
    }

    private fun applyEllipticalPushInPlace(
        curPx: IntArray,
        tmpPx: IntArray,
        w: Int,
        h: Int,
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float,
        pushDx: Float,
        pushDy: Float,
        personMask: FloatArray?,
        maskSize: Int,
        totalPx: Int,
        backgroundLock: Boolean
    ) {
        val minX = max(0, (cx - rx - 2f).toInt())
        val maxX = min(w - 1, (cx + rx + 2f).toInt())
        val minY = max(0, (cy - ry - 2f).toInt())
        val maxY = min(h - 1, (cy + ry + 2f).toInt())
        if (minX > maxX || minY > maxY) return

        syncRoi(curPx, tmpPx, w, minX, maxX, minY, maxY)
        val maxWf = (w - 1).toFloat()
        val maxHf = (h - 1).toFloat()

        for (y in minY..maxY) {
            val rowOff = y * w
            val ny = (y - cy) / ry
            val ny2 = ny * ny
            if (ny2 >= 1f) continue
            for (x in minX..maxX) {
                val nx = (x - cx) / rx
                val r2 = nx * nx + ny2
                if (r2 >= 1f) continue

                val maskW = safeMaskWeight(personMask, maskSize, totalPx, rowOff + x, backgroundLock)
                if (maskW <= 0.001f) continue

                val t = 1f - r2
                val falloff = t * t * (3f - 2f * t) * maskW
                val sx = (x - pushDx * falloff).coerceIn(0f, maxWf)
                val sy = (y - pushDy * falloff).coerceIn(0f, maxHf)
                tmpPx[rowOff + x] = sampleBilinear(curPx, w, h, sx, sy)
            }
        }

        syncRoi(tmpPx, curPx, w, minX, maxX, minY, maxY)
    }

    private fun applySwanNeckInPlace(
        curPx: IntArray,
        tmpPx: IntArray,
        w: Int,
        h: Int,
        person: DetectedPerson,
        intensity: Float,
        personMask: FloatArray?,
        maskSize: Int,
        totalPx: Int,
        backgroundLock: Boolean
    ) {
        val sC = person.shoulderCenter
        val hC = person.headCenter
        val nDx = sC.x - hC.x
        val nDy = sC.y - hC.y
        val nLen = hypot(nDx.toDouble(), nDy.toDouble()).toFloat().coerceAtLeast(24f)
        val ax = nDx / nLen
        val ay = nDy / nLen
        val px = ay
        val py = -ax

        val nc = person.neckCenter
        val rx = (person.shoulderWidth * 0.28f).coerceAtLeast(20f)
        val ry = (nLen * 0.72f).coerceAtLeast(22f)
        val pad = hypot(rx.toDouble(), ry.toDouble()).toFloat() + 4f

        val minX = max(0, (nc.x - pad).toInt())
        val maxX = min(w - 1, (nc.x + pad).toInt())
        val minY = max(0, (nc.y - pad).toInt())
        val maxY = min(h - 1, (nc.y + pad).toInt())
        if (minX > maxX || minY > maxY) return

        syncRoi(curPx, tmpPx, w, minX, maxX, minY, maxY)
        val squeeze = 0.26f * intensity.coerceIn(0f, 1f)
        val maxWf = (w - 1).toFloat()
        val maxHf = (h - 1).toFloat()

        for (y in minY..maxY) {
            val rowOff = y * w
            val dy = y - nc.y
            for (x in minX..maxX) {
                val dx = x - nc.x
                val projAlong = dx * ax + dy * ay
                val projLat = dx * px + dy * py
                val nx = projLat / rx
                val ny = projAlong / ry
                val r2 = nx * nx + ny * ny
                if (r2 >= 1f) continue

                val maskW = safeMaskWeight(personMask, maskSize, totalPx, rowOff + x, backgroundLock)
                if (maskW <= 0.001f) continue

                val falloff = (1f - r2) * (1f - r2)
                val disp = projLat * squeeze * falloff * maskW
                val sx = (x + px * disp).coerceIn(0f, maxWf)
                val sy = (y + py * disp).coerceIn(0f, maxHf)
                tmpPx[rowOff + x] = sampleBilinear(curPx, w, h, sx, sy)
            }
        }

        syncRoi(tmpPx, curPx, w, minX, maxX, minY, maxY)
    }

    private fun applyHeadSmallInPlace(
        curPx: IntArray,
        tmpPx: IntArray,
        w: Int,
        h: Int,
        person: DetectedPerson,
        intensity: Float,
        personMask: FloatArray?,
        maskSize: Int,
        totalPx: Int,
        backgroundLock: Boolean
    ) {
        val hc = person.headCenter
        val radius = (person.headRadius * 1.38f).coerceAtLeast(36f)
        val r2Max = radius * radius

        val minX = max(0, (hc.x - radius - 2f).toInt())
        val maxX = min(w - 1, (hc.x + radius + 2f).toInt())
        val minY = max(0, (hc.y - radius - 2f).toInt())
        val maxY = min(h - 1, (hc.y + radius + 2f).toInt())
        if (minX > maxX || minY > maxY) return

        syncRoi(curPx, tmpPx, w, minX, maxX, minY, maxY)

        // Uniform scale inside inner 45% protects eyes/nose/mouth from warping, then smoothstep tapers outer contour/hair
        val amt = 0.14f * intensity.coerceIn(0f, 1f)
        val innerR = 0.45f
        val outerSpan = 1f - innerR
        val maxWf = (w - 1).toFloat()
        val maxHf = (h - 1).toFloat()

        for (y in minY..maxY) {
            val rowOff = y * w
            val dy = y - hc.y
            val dy2 = dy * dy
            for (x in minX..maxX) {
                val dx = x - hc.x
                val dist2 = dx * dx + dy2
                if (dist2 >= r2Max) continue

                val maskW = safeMaskWeight(personMask, maskSize, totalPx, rowOff + x, backgroundLock)
                if (maskW <= 0.001f) continue

                val rNorm = (hypot(dx.toDouble(), dy.toDouble()).toFloat() / radius).coerceIn(0f, 1f)
                val falloff = if (rNorm <= innerR) {
                    1f
                } else {
                    val u = ((rNorm - innerR) / outerSpan).coerceIn(0f, 1f)
                    1f - (3f * u * u - 2f * u * u * u)
                }

                val factor = 1f + amt * falloff * maskW
                val sx = (hc.x + dx * factor).coerceIn(0f, maxWf)
                val sy = (hc.y + dy * factor).coerceIn(0f, maxHf)
                tmpPx[rowOff + x] = sampleBilinear(curPx, w, h, sx, sy)
            }
        }

        syncRoi(tmpPx, curPx, w, minX, maxX, minY, maxY)
    }

    private fun warpLimbSegmentInPlace(
        curPx: IntArray,
        tmpPx: IntArray,
        w: Int,
        h: Int,
        a: PointF,
        b: PointF,
        radius: Float,
        intensity: Float,
        personMask: FloatArray?,
        maskSize: Int,
        totalPx: Int,
        backgroundLock: Boolean,
        torsoStart: PointF? = null,
        torsoEnd: PointF? = null,
        torsoProtectRadius: Float = 0f
    ) {
        val str = intensity.coerceIn(0f, 1f)
        if (str <= 0.005f) return

        val abX = b.x - a.x
        val abY = b.y - a.y
        val len = hypot(abX.toDouble(), abY.toDouble()).toFloat()
        if (len < 12f) return

        val ux = abX / len
        val uy = abY / len
        val nxAxis = -uy
        val nyAxis = ux
        val r = radius.coerceAtLeast(16f)

        val minX = max(0, (min(a.x, b.x) - r - 4f).toInt())
        val maxX = min(w - 1, (max(a.x, b.x) + r + 4f).toInt())
        val minY = max(0, (min(a.y, b.y) - r - 4f).toInt())
        val maxY = min(h - 1, (max(a.y, b.y) + r + 4f).toInt())
        if (minX > maxX || minY > maxY) return

        syncRoi(curPx, tmpPx, w, minX, maxX, minY, maxY)

        val hasTorsoProtect = torsoStart != null && torsoEnd != null && torsoProtectRadius > 1f
        val tDx = if (hasTorsoProtect) torsoEnd!!.x - torsoStart!!.x else 0f
        val tDy = if (hasTorsoProtect) torsoEnd!!.y - torsoStart!!.y else 0f
        val tLen2 = (tDx * tDx + tDy * tDy).coerceAtLeast(1f)
        val protectInner = torsoProtectRadius * 0.45f
        val protectSpan = (torsoProtectRadius * 0.55f).coerceAtLeast(1f)

        val maxSqueeze = 0.30f * str
        val maxWf = (w - 1).toFloat()
        val maxHf = (h - 1).toFloat()

        for (y in minY..maxY) {
            val rowOff = y * w
            val py = y - a.y
            for (x in minX..maxX) {
                val px = x - a.x
                val t = (px * ux + py * uy) / len
                if (t < 0.06f || t > 0.94f) continue

                val lat = px * nxAxis + py * nyAxis
                val absLat = abs(lat)
                if (absLat >= r) continue

                val torsoW = if (hasTorsoProtect) {
                    val tTorso = (((x - torsoStart!!.x) * tDx + (y - torsoStart.y) * tDy) / tLen2).coerceIn(0f, 1f)
                    val cx = torsoStart.x + tDx * tTorso
                    val cy = torsoStart.y + tDy * tTorso
                    val distToTorso = hypot((x - cx).toDouble(), (y - cy).toDouble()).toFloat()
                    ((distToTorso - protectInner) / protectSpan).coerceIn(0f, 1f)
                } else 1f
                if (torsoW <= 0.001f) continue

                val maskW = safeMaskWeight(personMask, maskSize, totalPx, rowOff + x, backgroundLock)
                if (maskW <= 0.001f) continue

                val tNorm = (t - 0.06f) / 0.88f
                val t2 = 2f * tNorm - 1f
                val alongBase = (1f - t2 * t2).coerceIn(0f, 1f)
                val alongW = alongBase * alongBase

                val dNorm = absLat / r
                val radW = (1f - dNorm * dNorm) * (1f - dNorm * dNorm)

                val disp = lat * maxSqueeze * alongW * radW * maskW * torsoW
                val sx = (x + nxAxis * disp).coerceIn(0f, maxWf)
                val sy = (y + nyAxis * disp).coerceIn(0f, maxHf)
                tmpPx[rowOff + x] = sampleBilinear(curPx, w, h, sx, sy)
            }
        }

        syncRoi(tmpPx, curPx, w, minX, maxX, minY, maxY)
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
        val totalPx = w * h
        val maskSize = personMask?.size ?: 0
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
        val srcPixels = IntArray(totalPx)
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

                val maskWeight = safeMaskWeight(personMask, maskSize, totalPx, rowOff + x, backgroundLock, low = 0.12f, span = 0.55f)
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
        val totalPx = w * h
        val maskSize = personMask?.size ?: 0
        val rx = radiusX.coerceAtLeast(20f)
        val ry = radiusY.coerceAtLeast(20f)

        val minX = max(0, (centerX - rx - 2).toInt())
        val maxX = min(w - 1, (centerX + rx + 2).toInt())
        val minY = max(0, (centerY - ry - 2).toInt())
        val maxY = min(h - 1, (centerY + ry + 2).toInt())

        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val srcPixels = IntArray(totalPx)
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

                val maskWeight = safeMaskWeight(personMask, maskSize, totalPx, rowOff + x, backgroundLock, low = 0.12f, span = 0.55f)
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
        val totalPx = w * h
        val maskSize = personMask?.size ?: 0
        val rx = waistWidth.coerceAtLeast(30f)
        val ry = waistHeight.coerceAtLeast(30f)

        val minX = max(0, (centerX - rx).toInt())
        val maxX = min(w - 1, (centerX + rx).toInt())
        val minY = max(0, (centerY - ry).toInt())
        val maxY = min(h - 1, (centerY + ry).toInt())

        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val srcPixels = IntArray(totalPx)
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
                val xWeight = 1f - nx * nx

                val maskWeight = safeMaskWeight(personMask, maskSize, totalPx, rowOff + x, backgroundLock, low = 0.10f, span = 0.50f)
                if (maskWeight <= 0.001f) continue

                val squeeze = 1f + maxSqueeze * yWeight * xWeight * maskWeight
                val sx = (centerX + (x - centerX) * squeeze).coerceIn(0f, (w - 1).toFloat())
                outPixels[rowOff + x] = sampleBilinear(srcPixels, w, h, sx, y.toFloat())
            }
        }

        out.setPixels(outPixels, 0, w, 0, 0, w, h)
        return out
    }

    /**
     * Smooth C1 leg lengthening using Jacobian stretch(t) = 1 + 0.24 * intensity * sin(PI * t)^2
     * so boundary derivatives at y1 and y2 equal 1.0 without snapping background lines.
     */
    fun applyLegLengthen(
        src: Bitmap,
        topRatio: Float,
        bottomRatio: Float,
        intensity: Float
    ): Bitmap {
        val str = intensity.coerceIn(0f, 1f)
        if (str <= 0.01f) return src.copy(Bitmap.Config.ARGB_8888, true)

        val w = src.width
        val h = src.height
        val safeTop = topRatio.coerceIn(0.30f, 0.78f)
        val safeBot = bottomRatio.coerceIn(safeTop + 0.12f, 0.98f)
        val y1 = (h * safeTop).toInt().coerceIn(0, h - 2)
        val y2 = (h * safeBot).toInt().coerceIn(y1 + 1, h)
        val bandH = (y2 - y1).coerceAtLeast(20)

        val k = 0.24 * str
        val totalScale = 1.0 + 0.5 * k
        val newBandH = (bandH * totalScale).toInt()
        val extraH = newBandH - bandH
        if (extraH <= 0) return src.copy(Bitmap.Config.ARGB_8888, true)

        val newH = h + extraH
        val srcPx = IntArray(w * h)
        src.getPixels(srcPx, 0, w, 0, 0, w, h)
        val outPx = IntArray(w * newH)

        if (y1 > 0) {
            System.arraycopy(srcPx, 0, outPx, 0, y1 * w)
        }

        val twoPi = 2.0 * PI
        val maxSrcY = (h - 1).toFloat()
        for (dy in 0 until newBandH) {
            val u = dy.toDouble() / newBandH.toDouble()
            var t = u
            for (iter in 0 until 5) {
                val f = (t + 0.5 * k * (t - sin(twoPi * t) / twoPi)) / totalScale - u
                val sinPiT = sin(PI * t)
                val df = (1.0 + k * sinPiT * sinPiT) / totalScale
                t = (t - f / df).coerceIn(0.0, 1.0)
            }

            val srcY = (y1 + t * bandH).toFloat().coerceIn(0f, maxSrcY)
            val sy0 = srcY.toInt().coerceIn(0, h - 1)
            val sy1 = (sy0 + 1).coerceAtMost(h - 1)
            val fy = srcY - sy0
            val ify = 1f - fy

            val outRow = (y1 + dy) * w
            val row0 = sy0 * w
            val row1 = sy1 * w
            for (x in 0 until w) {
                val c0 = srcPx[row0 + x]
                val c1 = srcPx[row1 + x]
                val a = (Color.alpha(c0) * ify + Color.alpha(c1) * fy).toInt().coerceIn(0, 255)
                val r = (Color.red(c0) * ify + Color.red(c1) * fy).toInt().coerceIn(0, 255)
                val g = (Color.green(c0) * ify + Color.green(c1) * fy).toInt().coerceIn(0, 255)
                val b = (Color.blue(c0) * ify + Color.blue(c1) * fy).toInt().coerceIn(0, 255)
                outPx[outRow + x] = Color.argb(a, r, g, b)
            }
        }

        val bottomH = h - y2
        if (bottomH > 0) {
            System.arraycopy(srcPx, y2 * w, outPx, (y1 + newBandH) * w, bottomH * w)
        }

        val out = Bitmap.createBitmap(w, newH, Bitmap.Config.ARGB_8888)
        out.setPixels(outPx, 0, w, 0, 0, w, newH)
        return out
    }

    /**
     * 60fps in-place small-ROI Liquify Push stroke with multi-step subdivision for long drags.
     */
    fun applyPushWarpInPlace(
        target: Bitmap,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        radius: Float,
        strength: Float,
        personMask: FloatArray?,
        backgroundLock: Boolean
    ) {
        if (!target.isMutable) return
        val w = target.width
        val h = target.height
        val totalDx = (endX - startX) * strength.coerceIn(0.05f, 1.0f)
        val totalDy = (endY - startY) * strength.coerceIn(0.05f, 1.0f)
        val dist = hypot(totalDx.toDouble(), totalDy.toDouble()).toFloat()
        if (dist < 0.3f) return

        val r = radius.coerceAtLeast(16f)
        val r2 = r * r
        val maxStepLen = (r * 0.25f).coerceAtLeast(4f)
        val steps = ceil((dist / maxStepLen).toDouble()).toInt().coerceIn(1, 6)
        val stepDx = totalDx / steps
        val stepDy = totalDy / steps

        val minX = max(0, (min(startX, endX) - r - 4f).toInt())
        val maxX = min(w - 1, (max(startX, endX) + r + 4f).toInt())
        val minY = max(0, (min(startY, endY) - r - 4f).toInt())
        val maxY = min(h - 1, (max(startY, endY) + r + 4f).toInt())
        val roiW = maxX - minX + 1
        val roiH = maxY - minY + 1
        if (roiW <= 1 || roiH <= 1) return

        val roiSrc = IntArray(roiW * roiH)
        target.getPixels(roiSrc, 0, roiW, minX, minY, roiW, roiH)
        val roiOut = roiSrc.clone()

        val maskSize = personMask?.size ?: 0
        val totalPx = w * h
        val maxRoiXf = (roiW - 1).toFloat()
        val maxRoiYf = (roiH - 1).toFloat()

        for (step in 1..steps) {
            val frac = step.toFloat() / steps
            val cx = startX + (endX - startX) * frac
            val cy = startY + (endY - startY) * frac

            val lx0 = max(0, (cx - r - 2f).toInt() - minX)
            val lx1 = min(roiW - 1, (cx + r + 2f).toInt() - minX)
            val ly0 = max(0, (cy - r - 2f).toInt() - minY)
            val ly1 = min(roiH - 1, (cy + r + 2f).toInt() - minY)
            if (lx0 > lx1 || ly0 > ly1) continue

            if (steps > 1) {
                syncRoi(roiSrc, roiOut, roiW, lx0, lx1, ly0, ly1)
            }

            for (ly in ly0..ly1) {
                val imgY = minY + ly
                val vy = imgY - cy
                val vy2 = vy * vy
                val roiRow = ly * roiW
                val imgRow = imgY * w
                for (lx in lx0..lx1) {
                    val imgX = minX + lx
                    val vx = imgX - cx
                    val dist2 = vx * vx + vy2
                    if (dist2 >= r2) continue

                    val maskWeight = safeMaskWeight(personMask, maskSize, totalPx, imgRow + imgX, backgroundLock, low = 0.12f, span = 0.55f)
                    if (maskWeight <= 0.001f) continue

                    val t = 1f - dist2 / r2
                    val falloff = t * t * (3f - 2f * t)
                    val shift = falloff * maskWeight
                    val sx = (imgX - stepDx * shift - minX).coerceIn(0f, maxRoiXf)
                    val sy = (imgY - stepDy * shift - minY).coerceIn(0f, maxRoiYf)
                    roiOut[roiRow + lx] = sampleBilinear(roiSrc, roiW, roiH, sx, sy)
                }
            }

            if (step < steps) {
                syncRoi(roiOut, roiSrc, roiW, lx0, lx1, ly0, ly1)
            }
        }

        target.setPixels(roiOut, 0, roiW, minX, minY, roiW, roiH)
    }

    /**
     * 60fps in-place small-ROI Pinch (amount < 0) or Expand (amount > 0) brush dab.
     */
    fun applyPinchExpandInPlace(
        target: Bitmap,
        cx: Float,
        cy: Float,
        radius: Float,
        amount: Float,
        personMask: FloatArray?,
        backgroundLock: Boolean
    ) {
        if (!target.isMutable || abs(amount) < 0.005f) return
        val w = target.width
        val h = target.height
        val r = radius.coerceAtLeast(18f)
        val r2 = r * r

        val minX = max(0, (cx - r - 2f).toInt())
        val maxX = min(w - 1, (cx + r + 2f).toInt())
        val minY = max(0, (cy - r - 2f).toInt())
        val maxY = min(h - 1, (cy + r + 2f).toInt())
        val roiW = maxX - minX + 1
        val roiH = maxY - minY + 1
        if (roiW <= 1 || roiH <= 1) return

        val roiSrc = IntArray(roiW * roiH)
        target.getPixels(roiSrc, 0, roiW, minX, minY, roiW, roiH)
        val roiOut = roiSrc.clone()

        val clampedAmount = amount.coerceIn(-0.45f, 0.45f)
        val maskSize = personMask?.size ?: 0
        val totalPx = w * h
        val maxRoiXf = (roiW - 1).toFloat()
        val maxRoiYf = (roiH - 1).toFloat()

        for (ly in 0 until roiH) {
            val imgY = minY + ly
            val dy = imgY - cy
            val dy2 = dy * dy
            val roiRow = ly * roiW
            val imgRow = imgY * w
            for (lx in 0 until roiW) {
                val imgX = minX + lx
                val dx = imgX - cx
                val dist2 = dx * dx + dy2
                if (dist2 >= r2) continue

                val maskWeight = safeMaskWeight(personMask, maskSize, totalPx, imgRow + imgX, backgroundLock, low = 0.12f, span = 0.55f)
                if (maskWeight <= 0.001f) continue

                val rNorm2 = dist2 / r2
                val falloff = (1f - rNorm2) * (1f - rNorm2)
                val factor = 1f - clampedAmount * falloff * maskWeight
                val sx = (cx + dx * factor - minX).coerceIn(0f, maxRoiXf)
                val sy = (cy + dy * factor - minY).coerceIn(0f, maxRoiYf)
                roiOut[roiRow + lx] = sampleBilinear(roiSrc, roiW, roiH, sx, sy)
            }
        }

        target.setPixels(roiOut, 0, roiW, minX, minY, roiW, roiH)
    }

    /**
     * 60fps in-place ROI restore brush softly blending pixels back from cleanBase into target.
     */
    fun applyRestoreBrushInPlace(
        target: Bitmap,
        cleanBase: Bitmap,
        cx: Float,
        cy: Float,
        radius: Float,
        strength: Float
    ) {
        if (!target.isMutable || target.width != cleanBase.width || target.height != cleanBase.height) return
        val str = strength.coerceIn(0f, 1f)
        if (str <= 0.005f) return

        val w = target.width
        val h = target.height
        val r = radius.coerceAtLeast(16f)
        val r2 = r * r

        val minX = max(0, (cx - r - 2f).toInt())
        val maxX = min(w - 1, (cx + r + 2f).toInt())
        val minY = max(0, (cy - r - 2f).toInt())
        val maxY = min(h - 1, (cy + r + 2f).toInt())
        val roiW = maxX - minX + 1
        val roiH = maxY - minY + 1
        if (roiW <= 1 || roiH <= 1) return

        val targetPx = IntArray(roiW * roiH)
        val basePx = IntArray(roiW * roiH)
        target.getPixels(targetPx, 0, roiW, minX, minY, roiW, roiH)
        cleanBase.getPixels(basePx, 0, roiW, minX, minY, roiW, roiH)

        for (ly in 0 until roiH) {
            val dy = (minY + ly) - cy
            val dy2 = dy * dy
            val roiRow = ly * roiW
            for (lx in 0 until roiW) {
                val dx = (minX + lx) - cx
                val dist2 = dx * dx + dy2
                if (dist2 >= r2) continue

                val t = 1f - dist2 / r2
                val alpha = (t * t * (3f - 2f * t) * str).coerceIn(0f, 1f)
                if (alpha <= 0.001f) continue

                val idx = roiRow + lx
                val tc = targetPx[idx]
                val bc = basePx[idx]
                val inv = 1f - alpha
                val a = (Color.alpha(tc) * inv + Color.alpha(bc) * alpha).toInt().coerceIn(0, 255)
                val red = (Color.red(tc) * inv + Color.red(bc) * alpha).toInt().coerceIn(0, 255)
                val green = (Color.green(tc) * inv + Color.green(bc) * alpha).toInt().coerceIn(0, 255)
                val blue = (Color.blue(tc) * inv + Color.blue(bc) * alpha).toInt().coerceIn(0, 255)
                targetPx[idx] = Color.argb(a, red, green, blue)
            }
        }

        target.setPixels(targetPx, 0, roiW, minX, minY, roiW, roiH)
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

