package com.meihoan.editor.engine

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceLandmark
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class FaceAdjustments(
    val slimFace: Float = 0f,
    val cheekbone: Float = 0f,
    val chin: Float = 0f,
    val hairVolume: Float = 0f,
    val enlargeEyes: Float = 0f,
    val slimNose: Float = 0f,
    val smile: Float = 0f
) {
    fun hasAny(): Boolean = slimFace > 0.01f || cheekbone > 0.01f || chin > 0.01f ||
        hairVolume > 0.01f || enlargeEyes > 0.01f || slimNose > 0.01f || smile > 0.01f
}

data class SkinAdjustments(
    val smooth: Float = 0f,
    val brighten: Float = 0f,
    val sharpen: Float = 0f,
    val darkCircles: Float = 0f,
    val teethWhiten: Float = 0f,
    val skinGlow: Float = 0f
) {
    fun hasAny(): Boolean = smooth > 0.01f || brighten > 0.01f || sharpen > 0.01f ||
        darkCircles > 0.01f || teethWhiten > 0.01f || skinGlow > 0.01f
}

/**
 * Multi-person Face Reshaping, Skin Retouching, Makeup, and Background Lock segmentation engine.
 */
object FaceBeautyEngine {

    private val selfieSegmenter by lazy {
        val options = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
        Segmentation.getClient(options)
    }

    suspend fun detectPersonMask(bitmap: Bitmap): FloatArray? = suspendCancellableCoroutine { cont ->
        try {
            val image = InputImage.fromBitmap(bitmap, 0)
            selfieSegmenter.process(image)
                .addOnSuccessListener { mask ->
                    val mw = mask.width
                    val mh = mask.height
                    val buf = mask.buffer
                    buf.rewind()
                    val small = FloatArray(mw * mh)
                    for (i in small.indices) {
                        small[i] = buf.float
                    }
                    val bw = bitmap.width
                    val bh = bitmap.height
                    if (mw == bw && mh == bh) {
                        cont.resume(small)
                    } else {
                        val full = FloatArray(bw * bh)
                        val sx = mw.toFloat() / bw
                        val sy = mh.toFloat() / bh
                        for (y in 0 until bh) {
                            val my = (y * sy).toInt().coerceIn(0, mh - 1)
                            val mRow = my * mw
                            val bRow = y * bw
                            for (x in 0 until bw) {
                                val mx = (x * sx).toInt().coerceIn(0, mw - 1)
                                full[bRow + x] = small[mRow + mx]
                            }
                        }
                        cont.resume(full)
                    }
                }
                .addOnFailureListener { cont.resume(null) }
        } catch (_: Exception) {
            cont.resume(null)
        }
    }

    private fun safeMaskValue(personMask: FloatArray?, totalPx: Int, idx: Int): Float {
        if (personMask == null || personMask.isEmpty()) return 1f
        if (personMask.size == totalPx) {
            return personMask[idx.coerceIn(0, personMask.lastIndex)].coerceIn(0f, 1f)
        }
        val mapped = ((idx.toLong() * personMask.size) / totalPx.coerceAtLeast(1)).toInt()
            .coerceIn(0, personMask.lastIndex)
        return personMask[mapped].coerceIn(0f, 1f)
    }

    fun applyFaceReshapeMulti(
        src: Bitmap,
        faces: List<Face>,
        slimFace: Float,
        enlargeEyes: Float,
        slimNose: Float,
        personMask: FloatArray?,
        backgroundLock: Boolean
    ): Bitmap {
        return applyFaceReshapePro(
            src = src,
            faces = faces,
            adj = FaceAdjustments(
                slimFace = slimFace,
                enlargeEyes = enlargeEyes,
                slimNose = slimNose
            ),
            personMask = personMask,
            backgroundLock = backgroundLock
        )
    }

    fun applyFaceReshapePro(
        src: Bitmap,
        faces: List<Face>,
        adj: FaceAdjustments,
        personMask: FloatArray?,
        backgroundLock: Boolean
    ): Bitmap {
        var current = src.copy(Bitmap.Config.ARGB_8888, true)
        if (!adj.hasAny() || faces.isEmpty()) return current

        val validMask = if (personMask != null && personMask.size == current.width * current.height) {
            personMask
        } else {
            null
        }

        for (face in faces) {
            val box = face.boundingBox
            val faceW = box.width().toFloat().coerceAtLeast(60f)
            val faceH = box.height().toFloat().coerceAtLeast(60f)
            val cx = box.exactCenterX()
            val cy = box.exactCenterY()

            // 1. V-Line jaw slimming
            if (adj.slimFace > 0.02f) {
                val leftCheekX = box.left + faceW * 0.12f
                val rightCheekX = box.right - faceW * 0.12f
                val cheekY = box.top + faceH * 0.68f
                val pull = faceW * 0.09f * adj.slimFace
                val radius = faceW * 0.42f

                val s1 = BodyReshapeEngine.applyPushWarp(
                    current, leftCheekX, cheekY, leftCheekX + pull, cheekY - pull * 0.15f,
                    radius, 0.85f, validMask, backgroundLock
                )
                current.recycle()
                val s2 = BodyReshapeEngine.applyPushWarp(
                    s1, rightCheekX, cheekY, rightCheekX - pull, cheekY - pull * 0.15f,
                    radius, 0.85f, validMask, backgroundLock
                )
                s1.recycle()
                current = s2
            }

            // 2. Cheekbone narrowing (box.top + faceH * 0.48f)
            if (adj.cheekbone > 0.02f) {
                val cbY = box.top + faceH * 0.48f
                val leftCbX = box.left + faceW * 0.10f
                val rightCbX = box.right - faceW * 0.10f
                val pull = faceW * 0.075f * adj.cheekbone
                val radius = faceW * 0.34f

                val s1 = BodyReshapeEngine.applyPushWarp(
                    current, leftCbX, cbY, leftCbX + pull, cbY,
                    radius, 0.85f, validMask, backgroundLock
                )
                current.recycle()
                val s2 = BodyReshapeEngine.applyPushWarp(
                    s1, rightCbX, cbY, rightCbX - pull, cbY,
                    radius, 0.85f, validMask, backgroundLock
                )
                s1.recycle()
                current = s2
            }

            // 3. Chin refinement around MOUTH_BOTTOM / lower face
            if (adj.chin > 0.02f) {
                val mouthBotY = face.getLandmark(FaceLandmark.MOUTH_BOTTOM)?.position?.y
                val chinY = (mouthBotY?.plus(faceH * 0.07f) ?: (box.bottom - faceH * 0.09f))
                val chinRadius = faceW * 0.24f
                val chinPull = faceW * 0.065f * adj.chin
                val leftChinX = cx - faceW * 0.18f
                val rightChinX = cx + faceW * 0.18f

                val s1 = BodyReshapeEngine.applyPushWarp(
                    current, leftChinX, chinY, leftChinX + chinPull, chinY - chinPull * 0.20f,
                    chinRadius, 0.85f, validMask, backgroundLock
                )
                current.recycle()
                val s2 = BodyReshapeEngine.applyPushWarp(
                    s1, rightChinX, chinY, rightChinX - chinPull, chinY - chinPull * 0.20f,
                    chinRadius, 0.85f, validMask, backgroundLock
                )
                s1.recycle()
                current = s2
            }

            // 4. Hair volume Pro (top-head crown expansion)
            if (adj.hairVolume > 0.02f) {
                val s = BodyReshapeEngine.applyRadialWarp(
                    current,
                    cx,
                    box.top - faceH * 0.12f,
                    faceW * 0.65f,
                    faceH * 0.38f,
                    0.20f * adj.hairVolume,
                    validMask,
                    backgroundLock
                )
                current.recycle()
                current = s
            }

            // 5. Enlarge eyes
            if (adj.enlargeEyes > 0.02f) {
                val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
                    ?: contourAverage(face.getContour(FaceContour.LEFT_EYE)?.points)
                val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position
                    ?: contourAverage(face.getContour(FaceContour.RIGHT_EYE)?.points)
                val eyeR = faceW * 0.17f
                if (leftEye != null) {
                    val s = BodyReshapeEngine.applyRadialWarp(
                        current, leftEye.x, leftEye.y, eyeR, eyeR * 0.85f,
                        0.26f * adj.enlargeEyes, null, false
                    )
                    current.recycle()
                    current = s
                }
                if (rightEye != null) {
                    val s = BodyReshapeEngine.applyRadialWarp(
                        current, rightEye.x, rightEye.y, eyeR, eyeR * 0.85f,
                        0.26f * adj.enlargeEyes, null, false
                    )
                    current.recycle()
                    current = s
                }
            }

            // 6. Slim nose wings
            if (adj.slimNose > 0.02f) {
                val nose = face.getLandmark(FaceLandmark.NOSE_BASE)?.position
                    ?: contourAverage(face.getContour(FaceContour.NOSE_BOTTOM)?.points)
                    ?: PointF(cx, cy + faceH * 0.05f)
                val noseR = faceW * 0.16f
                val s = BodyReshapeEngine.applyRadialWarp(
                    current, nose.x, nose.y, noseR, noseR * 0.8f,
                    -0.24f * adj.slimNose, null, false
                )
                current.recycle()
                current = s
            }

            // 7. Smile corner lift
            if (adj.smile > 0.02f) {
                val lipPts = face.getContour(FaceContour.UPPER_LIP_TOP)?.points
                val mLeft = face.getLandmark(FaceLandmark.MOUTH_LEFT)?.position
                    ?: lipPts?.minByOrNull { it.x }
                val mRight = face.getLandmark(FaceLandmark.MOUTH_RIGHT)?.position
                    ?: lipPts?.maxByOrNull { it.x }
                val dy = -faceH * 0.035f * adj.smile
                val cornerR = faceW * 0.18f

                if (mLeft != null) {
                    val outSign = if (mLeft.x >= cx) 1f else -1f
                    val dx = outSign * faceW * 0.016f * adj.smile
                    val s = BodyReshapeEngine.applyPushWarp(
                        current, mLeft.x, mLeft.y, mLeft.x + dx, mLeft.y + dy,
                        cornerR, 1.0f, validMask, backgroundLock
                    )
                    current.recycle()
                    current = s
                }
                if (mRight != null) {
                    val outSign = if (mRight.x >= cx) 1f else -1f
                    val dx = outSign * faceW * 0.016f * adj.smile
                    val s = BodyReshapeEngine.applyPushWarp(
                        current, mRight.x, mRight.y, mRight.x + dx, mRight.y + dy,
                        cornerR, 1.0f, validMask, backgroundLock
                    )
                    current.recycle()
                    current = s
                }
            }
        }
        return current
    }

    fun applySkinAndHd(
        src: Bitmap,
        smoothAmount: Float,
        brightenAmount: Float,
        sharpenAmount: Float,
        personMask: FloatArray?
    ): Bitmap {
        return applySkinPro(
            src = src,
            faces = emptyList(),
            adj = SkinAdjustments(
                smooth = smoothAmount,
                brighten = brightenAmount,
                sharpen = sharpenAmount
            ),
            personMask = personMask
        )
    }

    fun applySkinPro(
        src: Bitmap,
        faces: List<Face>,
        adj: SkinAdjustments,
        personMask: FloatArray?
    ): Bitmap {
        val w = src.width
        val h = src.height
        val totalPx = w * h
        if (!adj.hasAny()) return src.copy(Bitmap.Config.ARGB_8888, true)

        val srcPx = IntArray(totalPx)
        src.getPixels(srcPx, 0, w, 0, 0, w, h)
        val outPx = srcPx.clone()

        var blurPx: IntArray? = null
        if (adj.smooth > 0.02f || adj.sharpen > 0.02f) {
            val blurScale = 4
            val bw = (w / blurScale).coerceAtLeast(1)
            val bh = (h / blurScale).coerceAtLeast(1)
            val small = Bitmap.createScaledBitmap(src, bw, bh, true)
            val blurredBmp = Bitmap.createScaledBitmap(small, w, h, true)
            small.recycle()
            blurPx = IntArray(totalPx).also {
                blurredBmp.getPixels(it, 0, w, 0, 0, w, h)
            }
            blurredBmp.recycle()
        }

        // Pass 1: Edge-preserving smooth + rosy skin brightening
        if (adj.smooth > 0.02f || adj.brighten > 0.02f) {
            val bPx = blurPx
            for (i in 0 until totalPx) {
                val c = srcPx[i]
                var r = Color.red(c).toFloat()
                var g = Color.green(c).toFloat()
                var bl = Color.blue(c).toFloat()
                val maskW = safeMaskValue(personMask, totalPx, i)

                if (bPx != null && adj.smooth > 0.02f && maskW > 0.15f && isSkinTone(r, g, bl)) {
                    val b = bPx[i]
                    val br = Color.red(b).toFloat()
                    val bg = Color.green(b).toFloat()
                    val bbl = Color.blue(b).toFloat()
                    val diff = (abs(r - br) + abs(g - bg) + abs(bl - bbl)) / 3f
                    val edgeProtect = (1f - diff / 34f).coerceIn(0f, 1f)
                    val alpha = adj.smooth * 0.72f * edgeProtect * maskW
                    r = r * (1f - alpha) + br * alpha
                    g = g * (1f - alpha) + bg * alpha
                    bl = bl * (1f - alpha) + bbl * alpha
                }

                if (adj.brighten > 0.02f && maskW > 0.15f && isSkinTone(r, g, bl)) {
                    val lift = adj.brighten * 26f * maskW
                    r = (r + lift).coerceAtMost(255f)
                    g = (g + lift * 0.96f).coerceAtMost(255f)
                    bl = (bl + lift * 0.92f).coerceAtMost(255f)
                }

                outPx[i] = Color.argb(Color.alpha(c), r.toInt().coerceIn(0, 255), g.toInt().coerceIn(0, 255), bl.toInt().coerceIn(0, 255))
            }
        }

        // Pass 2: Per-face Dark Circles removal, Teeth Whitening, and Glass-Skin Glow
        if (faces.isNotEmpty() && (adj.darkCircles > 0.02f || adj.teethWhiten > 0.02f || adj.skinGlow > 0.02f)) {
            for (face in faces) {
                if (adj.darkCircles > 0.02f) {
                    applyDarkCirclesRemoval(outPx, w, h, totalPx, face, adj.darkCircles, personMask)
                }
                if (adj.teethWhiten > 0.02f) {
                    applyTeethWhitening(outPx, w, h, face, adj.teethWhiten)
                }
                if (adj.skinGlow > 0.02f) {
                    applySkinGlowPass(outPx, w, h, totalPx, face, adj.skinGlow, personMask)
                }
            }
        }

        // Pass 3: HD Sharpen
        if (adj.sharpen > 0.02f && blurPx != null) {
            val sAmt = adj.sharpen * 1.15f
            for (i in 0 until totalPx) {
                val c = outPx[i]
                val s = srcPx[i]
                val b = blurPx[i]
                val r = (Color.red(c) + (Color.red(s) - Color.red(b)) * sAmt).toInt().coerceIn(0, 255)
                val g = (Color.green(c) + (Color.green(s) - Color.green(b)) * sAmt).toInt().coerceIn(0, 255)
                val bl = (Color.blue(c) + (Color.blue(s) - Color.blue(b)) * sAmt).toInt().coerceIn(0, 255)
                outPx[i] = Color.argb(Color.alpha(c), r, g, bl)
            }
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(outPx, 0, w, 0, 0, w, h)
        return out
    }

    private fun applyDarkCirclesRemoval(
        px: IntArray,
        w: Int,
        h: Int,
        totalPx: Int,
        face: Face,
        amount: Float,
        personMask: FloatArray?
    ) {
        val faceW = face.boundingBox.width().toFloat().coerceAtLeast(60f)
        val eyeSpecs = listOf(
            FaceContour.LEFT_EYE to FaceLandmark.LEFT_EYE,
            FaceContour.RIGHT_EYE to FaceLandmark.RIGHT_EYE
        )

        for ((contourType, lmType) in eyeSpecs) {
            val pts = face.getContour(contourType)?.points
            val eyeCx: Float
            val eyeBotY: Float
            val eyeW: Float
            val eyeH: Float
            if (!pts.isNullOrEmpty() && pts.size >= 4) {
                eyeCx = pts.map { it.x }.average().toFloat()
                val minX = pts.minOf { it.x }
                val maxX = pts.maxOf { it.x }
                val minY = pts.minOf { it.y }
                eyeBotY = pts.maxOf { it.y }
                eyeW = (maxX - minX).coerceAtLeast(faceW * 0.12f)
                eyeH = (eyeBotY - minY).coerceAtLeast(eyeW * 0.25f)
            } else {
                val lm = face.getLandmark(lmType)?.position ?: continue
                eyeCx = lm.x
                eyeW = faceW * 0.18f
                eyeH = eyeW * 0.42f
                eyeBotY = lm.y + eyeH * 0.48f
            }

            val ucX = eyeCx
            val ucY = eyeBotY + eyeH * 0.46f
            val rx = (eyeW * 0.58f).coerceAtLeast(8f)
            val ry = (eyeH * 0.54f).coerceAtLeast(5f)
            val topCutoff = eyeBotY - eyeH * 0.04f
            val topFadeSpan = (eyeH * 0.28f).coerceAtLeast(2f)

            val minX = max(0, (ucX - rx).toInt())
            val maxX = min(w - 1, (ucX + rx).toInt())
            val minY = max(0, max(topCutoff, ucY - ry).toInt())
            val maxY = min(h - 1, (ucY + ry).toInt())

            for (y in minY..maxY) {
                val topFade = ((y - topCutoff) / topFadeSpan).coerceIn(0f, 1f)
                if (topFade <= 0.01f) continue
                val ny = (y - ucY) / ry
                val ny2 = ny * ny
                val rowOff = y * w
                for (x in minX..maxX) {
                    val nx = (x - ucX) / rx
                    val d2 = nx * nx + ny2
                    if (d2 >= 1f) continue

                    val idx = rowOff + x
                    val maskW = safeMaskValue(personMask, totalPx, idx)
                    if (maskW <= 0.15f) continue

                    val c = px[idx]
                    val r = Color.red(c).toFloat()
                    val g = Color.green(c).toFloat()
                    val bl = Color.blue(c).toFloat()
                    if (r < 45f || g < 22f || bl < 15f) continue

                    val t = 1f - d2
                    val falloff = t * t * topFade * maskW * amount
                    val lift = 26f * falloff
                    // Warm & brighten gently to neutralize purple/blue under-eye shadow
                    val nr = (r + lift * 1.06f).roundToInt().coerceIn(0, 255)
                    val ng = (g + lift * 0.98f).roundToInt().coerceIn(0, 255)
                    val nbl = (bl + lift * 0.72f).roundToInt().coerceIn(0, 255)
                    px[idx] = Color.argb(Color.alpha(c), nr, ng, nbl)
                }
            }
        }
    }

    private fun applyTeethWhitening(
        px: IntArray,
        w: Int,
        h: Int,
        face: Face,
        amount: Float
    ) {
        val upperBottom = face.getContour(FaceContour.UPPER_LIP_BOTTOM)?.points
        val lowerTop = face.getContour(FaceContour.LOWER_LIP_TOP)?.points
        if (upperBottom.isNullOrEmpty() || lowerTop.isNullOrEmpty()) return

        val allPts = upperBottom + lowerTop
        val minX = max(0, allPts.minOf { it.x }.toInt() - 2)
        val maxX = min(w - 1, allPts.maxOf { it.x }.toInt() + 2)
        val minY = max(0, allPts.minOf { it.y }.toInt() - 2)
        val maxY = min(h - 1, allPts.maxOf { it.y }.toInt() + 2)
        val roiW = maxX - minX + 1
        val roiH = maxY - minY + 1
        if (roiW <= 4 || roiH <= 4) return

        val mouthMask = Bitmap.createBitmap(roiW, roiH, Bitmap.Config.ARGB_8888)
        val maskPx = IntArray(roiW * roiH)
        try {
            val canvas = Canvas(mouthMask).apply {
                translate(-minX.toFloat(), -minY.toFloat())
            }
            val path = Path().apply {
                moveTo(upperBottom[0].x, upperBottom[0].y)
                for (i in 1 until upperBottom.size) lineTo(upperBottom[i].x, upperBottom[i].y)
                for (p in lowerTop.reversed()) lineTo(p.x, p.y)
                close()
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
                maskFilter = BlurMaskFilter(1.2f, BlurMaskFilter.Blur.NORMAL)
            }
            canvas.drawPath(path, paint)
            mouthMask.getPixels(maskPx, 0, roiW, 0, 0, roiW, roiH)
        } finally {
            mouthMask.recycle()
        }

        for (ry in 0 until roiH) {
            val imgY = minY + ry
            val imgRow = imgY * w
            val mRow = ry * roiW
            for (rx in 0 until roiW) {
                val mAlpha = (maskPx[mRow + rx] ushr 24) / 255f
                if (mAlpha <= 0.1f) continue

                val idx = imgRow + (minX + rx)
                val c = px[idx]
                val r = Color.red(c).toFloat()
                val g = Color.green(c).toFloat()
                val bl = Color.blue(c).toFloat()
                val lum = 0.299f * r + 0.587f * g + 0.114f * bl
                val maxC = max(r, max(g, bl))
                val minC = min(r, min(g, bl))

                // Teeth heuristic: bright, non-red, low/moderate saturation
                if (r - g < 42f && lum > 85f && (maxC - minC) < 95f) {
                    val weight = (mAlpha * amount).coerceIn(0f, 1f)
                    val lift = 22f * weight
                    val avgRG = (r + g) * 0.5f
                    val blueLiftTarget = max(bl, avgRG * 0.98f)
                    val nr = (r + lift * 0.72f).roundToInt().coerceIn(0, 255)
                    val ng = (g + lift * 0.88f).roundToInt().coerceIn(0, 255)
                    val nbl = (bl + (blueLiftTarget - bl) * (0.42f * weight) + lift * 1.18f)
                        .roundToInt()
                        .coerceIn(0, 255)
                    px[idx] = Color.argb(Color.alpha(c), nr, ng, nbl)
                }
            }
        }
    }

    private fun applySkinGlowPass(
        px: IntArray,
        w: Int,
        h: Int,
        totalPx: Int,
        face: Face,
        amount: Float,
        personMask: FloatArray?
    ) {
        val box = face.boundingBox
        val faceW = box.width().toFloat().coerceAtLeast(60f)
        val faceH = box.height().toFloat().coerceAtLeast(60f)
        val fCx = box.exactCenterX()
        val fCy = box.top + faceH * 0.46f
        val rx = faceW * 0.46f
        val ry = faceH * 0.48f

        val minX = max(0, box.left)
        val maxX = min(w - 1, box.right)
        val minY = max(0, box.top)
        val maxY = min(h - 1, box.bottom)

        for (y in minY..maxY) {
            val ny = (y - fCy) / ry
            val ny2 = ny * ny
            if (ny2 >= 1f) continue
            val rowOff = y * w
            for (x in minX..maxX) {
                val nx = (x - fCx) / rx
                val d2 = nx * nx + ny2
                if (d2 >= 1f) continue

                val idx = rowOff + x
                val maskW = safeMaskValue(personMask, totalPx, idx)
                if (maskW <= 0.15f) continue

                val c = px[idx]
                val r = Color.red(c).toFloat()
                val g = Color.green(c).toFloat()
                val bl = Color.blue(c).toFloat()
                val lum = 0.299f * r + 0.587f * g + 0.114f * bl

                if (lum > 140f && isSkinTone(r, g, bl)) {
                    val glowFactor = ((lum - 140f) / 115f).coerceIn(0f, 1f)
                    val falloff = (1f - d2).coerceIn(0f, 1f)
                    val lift = amount * 28f * glowFactor * falloff * maskW
                    val nr = (r + lift).roundToInt().coerceIn(0, 255)
                    val ng = (g + lift * 0.98f).roundToInt().coerceIn(0, 255)
                    val nbl = (bl + lift * 0.95f).roundToInt().coerceIn(0, 255)
                    px[idx] = Color.argb(Color.alpha(c), nr, ng, nbl)
                }
            }
        }
    }

    fun applyBlemishHeal(src: Bitmap, cx: Float, cy: Float, radius: Float): Bitmap {
        val w = src.width
        val h = src.height
        val r = radius.coerceIn(8f, 80f)
        val rInt = r.toInt()
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)

        var sumR = 0L; var sumG = 0L; var sumB = 0L; var count = 0
        val outerMin = r * 1.15f
        val outerMax = r * 1.45f
        val yStart = max(0, (cy - outerMax).toInt())
        val yEnd = min(h - 1, (cy + outerMax).toInt())
        val xStart = max(0, (cx - outerMax).toInt())
        val xEnd = min(w - 1, (cx + outerMax).toInt())

        for (y in yStart..yEnd) {
            for (x in xStart..xEnd) {
                val d = kotlin.math.hypot((x - cx).toDouble(), (y - cy).toDouble()).toFloat()
                if (d in outerMin..outerMax) {
                    val c = px[y * w + x]
                    sumR += Color.red(c)
                    sumG += Color.green(c)
                    sumB += Color.blue(c)
                    count++
                }
            }
        }
        if (count == 0) return out

        val avgR = (sumR / count).toFloat()
        val avgG = (sumG / count).toFloat()
        val avgB = (sumB / count).toFloat()

        val minY = max(0, (cy - rInt).toInt())
        val maxY = min(h - 1, (cy + rInt).toInt())
        val minX = max(0, (cx - rInt).toInt())
        val maxX = min(w - 1, (cx + rInt).toInt())

        for (y in minY..maxY) {
            for (x in minX..maxX) {
                val d = kotlin.math.hypot((x - cx).toDouble(), (y - cy).toDouble()).toFloat()
                if (d >= r) continue
                val t = 1f - d / r
                val alpha = (t * t * 0.92f).coerceIn(0f, 0.92f)
                val orig = px[y * w + x]
                val nr = (Color.red(orig) * (1f - alpha) + avgR * alpha).toInt().coerceIn(0, 255)
                val ng = (Color.green(orig) * (1f - alpha) + avgG * alpha).toInt().coerceIn(0, 255)
                val nb = (Color.blue(orig) * (1f - alpha) + avgB * alpha).toInt().coerceIn(0, 255)
                px[y * w + x] = Color.argb(Color.alpha(orig), nr, ng, nb)
            }
        }

        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    fun applyMakeupMulti(
        src: Bitmap,
        faces: List<Face>,
        lipColor: Int,
        lipIntensity: Float,
        blushIntensity: Float,
        browIntensity: Float
    ): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        if (faces.isEmpty()) return out

        val canvas = Canvas(out)
        for (face in faces) {
            val faceW = face.boundingBox.width().toFloat().coerceAtLeast(60f)

            if (lipIntensity > 0.02f) {
                val upperTop = face.getContour(FaceContour.UPPER_LIP_TOP)?.points
                val upperBottom = face.getContour(FaceContour.UPPER_LIP_BOTTOM)?.points
                val lowerTop = face.getContour(FaceContour.LOWER_LIP_TOP)?.points
                val lowerBottom = face.getContour(FaceContour.LOWER_LIP_BOTTOM)?.points

                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = lipColor
                    alpha = (lipIntensity * 135).toInt().coerceIn(0, 180)
                    style = Paint.Style.FILL
                    maskFilter = BlurMaskFilter((faceW * 0.015f).coerceAtLeast(2f), BlurMaskFilter.Blur.NORMAL)
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
                }

                if (!upperTop.isNullOrEmpty() && !upperBottom.isNullOrEmpty()) {
                    val path = Path()
                    path.moveTo(upperTop[0].x, upperTop[0].y)
                    for (p in upperTop) path.lineTo(p.x, p.y)
                    for (p in upperBottom.reversed()) path.lineTo(p.x, p.y)
                    path.close()
                    canvas.drawPath(path, paint)
                }
                if (!lowerTop.isNullOrEmpty() && !lowerBottom.isNullOrEmpty()) {
                    val path = Path()
                    path.moveTo(lowerTop[0].x, lowerTop[0].y)
                    for (p in lowerTop) path.lineTo(p.x, p.y)
                    for (p in lowerBottom.reversed()) path.lineTo(p.x, p.y)
                    path.close()
                    canvas.drawPath(path, paint)
                }
            }

            if (blushIntensity > 0.02f) {
                val leftCheek = face.getLandmark(FaceLandmark.LEFT_CHEEK)?.position
                val rightCheek = face.getLandmark(FaceLandmark.RIGHT_CHEEK)?.position
                val r = (faceW * 0.20f).coerceAtLeast(20f)
                val blushAlpha = (blushIntensity * 95).toInt().coerceIn(0, 120)
                val centerColor = Color.argb(blushAlpha, 245, 105, 130)

                listOfNotNull(leftCheek, rightCheek).forEach { pt ->
                    val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        shader = RadialGradient(
                            pt.x, pt.y, r,
                            intArrayOf(centerColor, transparentOf(centerColor)),
                            floatArrayOf(0f, 1f),
                            Shader.TileMode.CLAMP
                        )
                    }
                    canvas.drawCircle(pt.x, pt.y, r, p)
                }
            }

            if (browIntensity > 0.02f) {
                val browPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb((browIntensity * 110).toInt().coerceIn(0, 140), 58, 42, 36)
                    style = Paint.Style.STROKE
                    strokeWidth = (faceW * 0.028f).coerceAtLeast(4f)
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    maskFilter = BlurMaskFilter((faceW * 0.014f).coerceAtLeast(2f), BlurMaskFilter.Blur.NORMAL)
                }
                listOf(
                    face.getContour(FaceContour.LEFT_EYEBROW_TOP)?.points,
                    face.getContour(FaceContour.RIGHT_EYEBROW_TOP)?.points
                ).forEach { pts ->
                    if (!pts.isNullOrEmpty() && pts.size >= 2) {
                        val path = Path()
                        path.moveTo(pts[0].x, pts[0].y)
                        for (i in 1 until pts.size) path.lineTo(pts[i].x, pts[i].y)
                        canvas.drawPath(path, browPaint)
                    }
                }
            }
        }

        return out
    }

    private fun transparentOf(color: Int): Int = color and 0x00FFFFFF

    private fun contourAverage(pts: List<PointF>?): PointF? {
        if (pts.isNullOrEmpty()) return null
        var sx = 0f
        var sy = 0f
        for (p in pts) {
            sx += p.x
            sy += p.y
        }
        return PointF(sx / pts.size, sy / pts.size)
    }

    private fun isSkinTone(r: Float, g: Float, b: Float): Boolean {
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        return r > 80f && g > 38f && b > 20f &&
            (maxC - minC) > 12f &&
            abs(r - g) > 8f &&
            r > g && r > b
    }
}
