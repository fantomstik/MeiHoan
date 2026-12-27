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

    fun applyFaceReshapeMulti(
        src: Bitmap,
        faces: List<Face>,
        slimFace: Float,
        enlargeEyes: Float,
        slimNose: Float,
        personMask: FloatArray?,
        backgroundLock: Boolean
    ): Bitmap {
        var current = src.copy(Bitmap.Config.ARGB_8888, true)
        for (face in faces) {
            val box = face.boundingBox
            val faceW = box.width().toFloat().coerceAtLeast(60f)
            val faceH = box.height().toFloat().coerceAtLeast(60f)
            val cx = box.exactCenterX()
            val cy = box.exactCenterY()

            if (slimFace > 0.02f) {
                val leftCheekX = box.left + faceW * 0.12f
                val rightCheekX = box.right - faceW * 0.12f
                val cheekY = box.top + faceH * 0.68f
                val pull = faceW * 0.09f * slimFace
                val radius = faceW * 0.42f

                val s1 = BodyReshapeEngine.applyPushWarp(
                    current, leftCheekX, cheekY, leftCheekX + pull, cheekY - pull * 0.15f,
                    radius, 0.85f, personMask, backgroundLock
                )
                current.recycle()
                val s2 = BodyReshapeEngine.applyPushWarp(
                    s1, rightCheekX, cheekY, rightCheekX - pull, cheekY - pull * 0.15f,
                    radius, 0.85f, personMask, backgroundLock
                )
                s1.recycle()
                current = s2
            }

            if (enlargeEyes > 0.02f) {
                val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
                val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position
                val eyeR = faceW * 0.17f
                if (leftEye != null) {
                    val s = BodyReshapeEngine.applyRadialWarp(
                        current, leftEye.x, leftEye.y, eyeR, eyeR * 0.85f,
                        0.26f * enlargeEyes, null, false
                    )
                    current.recycle()
                    current = s
                }
                if (rightEye != null) {
                    val s = BodyReshapeEngine.applyRadialWarp(
                        current, rightEye.x, rightEye.y, eyeR, eyeR * 0.85f,
                        0.26f * enlargeEyes, null, false
                    )
                    current.recycle()
                    current = s
                }
            }

            if (slimNose > 0.02f) {
                val nose = face.getLandmark(FaceLandmark.NOSE_BASE)?.position
                    ?: PointF(cx, cy + faceH * 0.05f)
                val noseR = faceW * 0.16f
                val s = BodyReshapeEngine.applyRadialWarp(
                    current, nose.x, nose.y, noseR, noseR * 0.8f,
                    -0.24f * slimNose, null, false
                )
                current.recycle()
                current = s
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
        val w = src.width
        val h = src.height
        val srcPx = IntArray(w * h)
        src.getPixels(srcPx, 0, w, 0, 0, w, h)
        val outPx = srcPx.clone()

        if (smoothAmount > 0.02f || sharpenAmount > 0.02f) {
            val blurScale = 4
            val bw = (w / blurScale).coerceAtLeast(1)
            val bh = (h / blurScale).coerceAtLeast(1)
            val small = Bitmap.createScaledBitmap(src, bw, bh, true)
            val blurredBmp = Bitmap.createScaledBitmap(small, w, h, true)
            small.recycle()
            val blurPx = IntArray(w * h)
            blurredBmp.getPixels(blurPx, 0, w, 0, 0, w, h)
            blurredBmp.recycle()

            for (i in srcPx.indices) {
                val c = srcPx[i]
                val b = blurPx[i]
                var r = Color.red(c).toFloat()
                var g = Color.green(c).toFloat()
                var bl = Color.blue(c).toFloat()

                val br = Color.red(b).toFloat()
                val bg = Color.green(b).toFloat()
                val bbl = Color.blue(b).toFloat()

                val maskW = if (personMask != null) personMask[i].coerceIn(0f, 1f) else 1f

                if (smoothAmount > 0.02f && maskW > 0.15f && isSkinTone(r, g, bl)) {
                    val diff = (abs(r - br) + abs(g - bg) + abs(bl - bbl)) / 3f
                    val edgeProtect = (1f - diff / 34f).coerceIn(0f, 1f)
                    val alpha = smoothAmount * 0.72f * edgeProtect * maskW
                    r = r * (1f - alpha) + br * alpha
                    g = g * (1f - alpha) + bg * alpha
                    bl = bl * (1f - alpha) + bbl * alpha
                }

                if (brightenAmount > 0.02f && maskW > 0.15f && isSkinTone(r, g, bl)) {
                    val lift = brightenAmount * 26f * maskW
                    r = (r + lift).coerceAtMost(255f)
                    g = (g + lift * 0.96f).coerceAtMost(255f)
                    bl = (bl + lift * 0.92f).coerceAtMost(255f)
                }

                if (sharpenAmount > 0.02f) {
                    val sAmt = sharpenAmount * 1.15f
                    r = (r + (r - br) * sAmt).coerceIn(0f, 255f)
                    g = (g + (g - bg) * sAmt).coerceIn(0f, 255f)
                    bl = (bl + (bl - bbl) * sAmt).coerceIn(0f, 255f)
                }

                outPx[i] = Color.argb(Color.alpha(c), r.toInt(), g.toInt(), bl.toInt())
            }
        } else if (brightenAmount > 0.02f) {
            for (i in srcPx.indices) {
                val c = srcPx[i]
                var r = Color.red(c).toFloat()
                var g = Color.green(c).toFloat()
                var bl = Color.blue(c).toFloat()
                val maskW = if (personMask != null) personMask[i].coerceIn(0f, 1f) else 1f
                if (maskW > 0.15f && isSkinTone(r, g, bl)) {
                    val lift = brightenAmount * 26f * maskW
                    r = (r + lift).coerceAtMost(255f)
                    g = (g + lift * 0.96f).coerceAtMost(255f)
                    bl = (bl + lift * 0.92f).coerceAtMost(255f)
                }
                outPx[i] = Color.argb(Color.alpha(c), r.toInt(), g.toInt(), bl.toInt())
            }
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(outPx, 0, w, 0, 0, w, h)
        return out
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
                            intArrayOf(centerColor, Color.TRANSPARENT),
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

    private fun isSkinTone(r: Float, g: Float, b: Float): Boolean {
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        return r > 80f && g > 38f && b > 20f &&
            (maxC - minC) > 12f &&
            abs(r - g) > 8f &&
            r > g && r > b
    }
}
