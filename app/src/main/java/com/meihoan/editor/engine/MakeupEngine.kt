package com.meihoan.editor.engine

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RadialGradient
import android.graphics.Shader
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceLandmark
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class LipFinish(val id: String, val label: String) {
    MATTE("lip_matte", "Mịn lì"),
    GLOSS("lip_gloss", "Căng bóng"),
    GRADIENT("lip_gradient", "Lòng môi")
}

enum class BlushStyle(val id: String, val label: String, val color: Int, val highDrunk: Boolean) {
    PEACH("blush_peach", "● Đào ngọt", Color.parseColor("#F47B8E"), false),
    CORAL("blush_coral", "● Cam nắng", Color.parseColor("#F27D52"), false),
    DOUYIN("blush_douyin", "● Dưới mắt Douyin", Color.parseColor("#E85D88"), true),
    ROSE("blush_rose", "● Hồng khô", Color.parseColor("#C96A7B"), false)
}

enum class DecorStyle(val id: String, val label: String) {
    FRECKLES("decor_freckles", "🔸 Tàn nhang nắng"),
    BEAUTY_MARK("decor_mole", "⚫ Nốt ruồi duyên"),
    KIRA_BLING("decor_bling", "✨ Nhũ mắt Kira")
}

data class ColorSwatch(val id: String, val label: String, val color: Int)

enum class MakeupStylePreset(val id: String, val label: String) {
    NONE("style_none", "↺ Tắt Style"),
    DOUYIN("style_douyin", "🔥 Douyin Tỷ Tỷ"),
    KOREAN("style_korean", "🌸 Hàn Trong Trẻo"),
    PEACH("style_peach", "🍑 Đào Ngọt"),
    WESTERN("style_western", "💃 Tây Glam"),
    ROSEWOOD("style_rosewood", "🌹 Hồng Đất"),
    NATURAL("style_natural", "🌿 Tự Nhiên MLBB")
}

data class MakeupConfig(
    val styleId: String = "style_none",
    val styleIntensity: Float = 0.70f,
    val lipIntensity: Float = 0f,
    val lipColor: Int = DEFAULT_LIP_COLOR,
    val lipFinish: LipFinish = LipFinish.GLOSS,
    val eyeshadowIntensity: Float = 0f,
    val eyeshadowColor: Int = DEFAULT_EYESHADOW_COLOR,
    val eyelinerIntensity: Float = 0f,
    val aegyoSalIntensity: Float = 0f,
    val lensIntensity: Float = 0f,
    val lensColor: Int = DEFAULT_LENS_COLOR,
    val lensCatchlightOnly: Boolean = false,
    val browIntensity: Float = 0f,
    val browColor: Int = DEFAULT_BROW_COLOR,
    val blushIntensity: Float = 0f,
    val blushStyle: BlushStyle = BlushStyle.PEACH,
    val contourIntensity: Float = 0f,
    val highlightIntensity: Float = 0f,
    val decorIntensity: Float = 0f,
    val decorStyle: DecorStyle = DecorStyle.FRECKLES,
    val hairIntensity: Float = 0f,
    val hairColor: Int = DEFAULT_HAIR_COLOR
) {
    companion object {
        private val DEFAULT_LIP_COLOR = Color.parseColor("#B83242")
        private val DEFAULT_EYESHADOW_COLOR = Color.parseColor("#D9778B")
        private val DEFAULT_LENS_COLOR = Color.parseColor("#7A5238")
        private val DEFAULT_BROW_COLOR = Color.parseColor("#43322B")
        private val DEFAULT_HAIR_COLOR = Color.parseColor("#6B4C3B")
    }

    fun hasAny(): Boolean =
        lipIntensity > 0.01f ||
            eyeshadowIntensity > 0.01f ||
            eyelinerIntensity > 0.01f ||
            aegyoSalIntensity > 0.01f ||
            lensIntensity > 0.01f ||
            browIntensity > 0.01f ||
            blushIntensity > 0.01f ||
            contourIntensity > 0.01f ||
            highlightIntensity > 0.01f ||
            decorIntensity > 0.01f ||
            hairIntensity > 0.01f

    fun activeSummary(): String {
        val parts = ArrayList<String>(11)
        if (lipIntensity > 0.01f) parts.add("Son")
        if (eyeshadowIntensity > 0.01f) parts.add("Phấn mắt")
        if (eyelinerIntensity > 0.01f) parts.add("Kẻ mắt")
        if (aegyoSalIntensity > 0.01f) parts.add("Bọng mắt")
        if (lensIntensity > 0.01f) parts.add("Lens")
        if (browIntensity > 0.01f) parts.add("Mày")
        if (blushIntensity > 0.01f) parts.add("Má hồng")
        if (contourIntensity > 0.01f) parts.add("Tạo khối")
        if (highlightIntensity > 0.01f) parts.add("Bắt sáng")
        if (decorIntensity > 0.01f) {
            parts.add(
                when (decorStyle) {
                    DecorStyle.FRECKLES -> "Tàn nhang"
                    DecorStyle.BEAUTY_MARK -> "Nốt ruồi"
                    DecorStyle.KIRA_BLING -> "Nhũ Kira"
                }
            )
        }
        if (hairIntensity > 0.01f) parts.add("Nhuộm tóc")
        return parts.joinToString(" • ")
    }
}

/**
 * Multi-layer Makeup Studio & Hair Dye engine (Meitu/Wink style).
 * Uses Soft-Light, Multiply, and Screen ROI compositing layers to preserve natural skin & hair texture.
 */
object MakeupEngine {

    val LIP_SWATCHES: List<ColorSwatch> = listOf(
        ColorSwatch("lip_red_earth", "Đỏ đất", Color.parseColor("#B83242")),
        ColorSwatch("lip_peach", "Hồng đào", Color.parseColor("#E86A82")),
        ColorSwatch("lip_coral", "Cam san hô", Color.parseColor("#E85C4A")),
        ColorSwatch("lip_wine", "Đỏ rượu", Color.parseColor("#7D1D36")),
        ColorSwatch("lip_rosewood", "Hồng đất", Color.parseColor("#C26675")),
        ColorSwatch("lip_ruby", "Đỏ Ruby", Color.parseColor("#C91F37")),
        ColorSwatch("lip_burnt", "Cam cháy", Color.parseColor("#C84B31")),
        ColorSwatch("lip_milk_tea", "Nâu trà sữa", Color.parseColor("#A45A52"))
    )

    val EYESHADOW_SWATCHES: List<ColorSwatch> = listOf(
        ColorSwatch("es_peach", "Hồng đào", Color.parseColor("#D9778B")),
        ColorSwatch("es_coral", "Cam đất", Color.parseColor("#C86D51")),
        ColorSwatch("es_smoky", "Nâu khói", Color.parseColor("#6E5048")),
        ColorSwatch("es_wine", "Hồng rượu", Color.parseColor("#9E4760")),
        ColorSwatch("es_champagne", "Nhũ Champagne", Color.parseColor("#E8C39E"))
    )

    val LENS_SWATCHES: List<ColorSwatch> = listOf(
        ColorSwatch("lens_catchlight", "Sáng mắt tự nhiên", 0),
        ColorSwatch("lens_tea", "Nâu trà", Color.parseColor("#7A5238")),
        ColorSwatch("lens_gray", "Xám Tây", Color.parseColor("#6E7B85")),
        ColorSwatch("lens_smoke_blue", "Xanh khói", Color.parseColor("#4D7691")),
        ColorSwatch("lens_amber", "Hổ phách", Color.parseColor("#A67438"))
    )

    val BROW_SWATCHES: List<ColorSwatch> = listOf(
        ColorSwatch("brow_natural", "Nâu tự nhiên", Color.parseColor("#43322B")),
        ColorSwatch("brow_dark", "Nâu đen", Color.parseColor("#2A2321")),
        ColorSwatch("brow_west", "Nâu Tây", Color.parseColor("#664938")),
        ColorSwatch("brow_ash", "Nâu khói", Color.parseColor("#544D4A"))
    )

    val HAIR_SWATCHES: List<ColorSwatch> = listOf(
        ColorSwatch("hair_tea", "Nâu trà lạnh", Color.parseColor("#6B4C3B")),
        ColorSwatch("hair_wine", "Đỏ rượu vang", Color.parseColor("#6E2233")),
        ColorSwatch("hair_ash", "Nâu khói", Color.parseColor("#5E5552")),
        ColorSwatch("hair_pink", "Hồng khói", Color.parseColor("#9E5A6F")),
        ColorSwatch("hair_violet", "Tím khói", Color.parseColor("#5C456E"))
    )

    fun configForStyle(styleId: String, masterIntensity: Float): MakeupConfig {
        val m = masterIntensity.coerceIn(0f, 1f)
        if (styleId == MakeupStylePreset.NONE.id || m <= 0.01f) {
            return MakeupConfig()
        }
        return when (styleId) {
            MakeupStylePreset.DOUYIN.id -> MakeupConfig(
                styleId = styleId,
                styleIntensity = m,
                lipIntensity = 0.80f * m,
                lipColor = LIP_SWATCHES[5].color, // Ruby
                lipFinish = LipFinish.GLOSS,
                eyeshadowIntensity = 0.62f * m,
                eyeshadowColor = EYESHADOW_SWATCHES[3].color, // Wine
                eyelinerIntensity = 0.78f * m,
                aegyoSalIntensity = 0.75f * m,
                lensIntensity = 0.58f * m,
                lensColor = LENS_SWATCHES[1].color, // Tea
                lensCatchlightOnly = false,
                browIntensity = 0.55f * m,
                browColor = BROW_SWATCHES[0].color,
                blushIntensity = 0.68f * m,
                blushStyle = BlushStyle.DOUYIN,
                contourIntensity = 0.52f * m,
                highlightIntensity = 0.68f * m,
                decorIntensity = 0.65f * m,
                decorStyle = DecorStyle.KIRA_BLING
            )

            MakeupStylePreset.KOREAN.id -> MakeupConfig(
                styleId = styleId,
                styleIntensity = m,
                lipIntensity = 0.66f * m,
                lipColor = LIP_SWATCHES[1].color, // Peach
                lipFinish = LipFinish.GRADIENT,
                eyeshadowIntensity = 0.38f * m,
                eyeshadowColor = EYESHADOW_SWATCHES[0].color, // Peach
                eyelinerIntensity = 0.36f * m,
                aegyoSalIntensity = 0.62f * m,
                lensIntensity = 0.55f * m,
                lensColor = LENS_SWATCHES[0].color,
                lensCatchlightOnly = true,
                browIntensity = 0.38f * m,
                browColor = BROW_SWATCHES[0].color,
                blushIntensity = 0.48f * m,
                blushStyle = BlushStyle.PEACH,
                contourIntensity = 0.22f * m,
                highlightIntensity = 0.45f * m,
                decorIntensity = 0.28f * m,
                decorStyle = DecorStyle.KIRA_BLING
            )

            MakeupStylePreset.PEACH.id -> MakeupConfig(
                styleId = styleId,
                styleIntensity = m,
                lipIntensity = 0.72f * m,
                lipColor = LIP_SWATCHES[2].color, // Coral
                lipFinish = LipFinish.GLOSS,
                eyeshadowIntensity = 0.52f * m,
                eyeshadowColor = EYESHADOW_SWATCHES[1].color, // Coral
                eyelinerIntensity = 0.42f * m,
                aegyoSalIntensity = 0.52f * m,
                lensIntensity = 0.48f * m,
                lensColor = LENS_SWATCHES[1].color, // Tea
                lensCatchlightOnly = false,
                browIntensity = 0.42f * m,
                browColor = BROW_SWATCHES[0].color,
                blushIntensity = 0.66f * m,
                blushStyle = BlushStyle.PEACH,
                contourIntensity = 0.25f * m,
                highlightIntensity = 0.48f * m,
                decorIntensity = 0.36f * m,
                decorStyle = DecorStyle.FRECKLES
            )

            MakeupStylePreset.WESTERN.id -> MakeupConfig(
                styleId = styleId,
                styleIntensity = m,
                lipIntensity = 0.84f * m,
                lipColor = LIP_SWATCHES[0].color, // Red earth
                lipFinish = LipFinish.MATTE,
                eyeshadowIntensity = 0.78f * m,
                eyeshadowColor = EYESHADOW_SWATCHES[2].color, // Smoky
                eyelinerIntensity = 0.86f * m,
                aegyoSalIntensity = 0.14f * m,
                lensIntensity = 0.65f * m,
                lensColor = LENS_SWATCHES[2].color, // Gray
                lensCatchlightOnly = false,
                browIntensity = 0.72f * m,
                browColor = BROW_SWATCHES[2].color, // West
                blushIntensity = 0.46f * m,
                blushStyle = BlushStyle.CORAL,
                contourIntensity = 0.78f * m,
                highlightIntensity = 0.72f * m,
                decorIntensity = 0.42f * m,
                decorStyle = DecorStyle.FRECKLES
            )

            MakeupStylePreset.ROSEWOOD.id -> MakeupConfig(
                styleId = styleId,
                styleIntensity = m,
                lipIntensity = 0.75f * m,
                lipColor = LIP_SWATCHES[4].color, // Rosewood
                lipFinish = LipFinish.MATTE,
                eyeshadowIntensity = 0.56f * m,
                eyeshadowColor = EYESHADOW_SWATCHES[3].color, // Wine
                eyelinerIntensity = 0.54f * m,
                aegyoSalIntensity = 0.36f * m,
                lensIntensity = 0.45f * m,
                lensColor = LENS_SWATCHES[4].color, // Amber
                lensCatchlightOnly = false,
                browIntensity = 0.50f * m,
                browColor = BROW_SWATCHES[1].color, // Dark
                blushIntensity = 0.58f * m,
                blushStyle = BlushStyle.ROSE,
                contourIntensity = 0.46f * m,
                highlightIntensity = 0.44f * m,
                decorIntensity = 0.56f * m,
                decorStyle = DecorStyle.BEAUTY_MARK
            )

            MakeupStylePreset.NATURAL.id -> MakeupConfig(
                styleId = styleId,
                styleIntensity = m,
                lipIntensity = 0.42f * m,
                lipColor = LIP_SWATCHES[7].color, // Milk tea
                lipFinish = LipFinish.MATTE,
                eyeshadowIntensity = 0.28f * m,
                eyeshadowColor = EYESHADOW_SWATCHES[4].color, // Champagne
                eyelinerIntensity = 0.24f * m,
                aegyoSalIntensity = 0.28f * m,
                lensIntensity = 0.40f * m,
                lensColor = LENS_SWATCHES[0].color,
                lensCatchlightOnly = true,
                browIntensity = 0.34f * m,
                browColor = BROW_SWATCHES[0].color,
                blushIntensity = 0.32f * m,
                blushStyle = BlushStyle.PEACH,
                contourIntensity = 0.20f * m,
                highlightIntensity = 0.28f * m,
                decorIntensity = 0f,
                decorStyle = DecorStyle.FRECKLES
            )

            else -> MakeupConfig()
        }
    }

    fun applyMakeupStudio(
        src: Bitmap,
        faces: List<Face>,
        config: MakeupConfig,
        personMask: FloatArray?
    ): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        if (faces.isEmpty() || !config.hasAny()) return out

        val imgW = out.width
        val imgH = out.height

        if (config.hairIntensity > 0.02f) {
            applyHairDye(out, faces, config.hairColor, config.hairIntensity.coerceIn(0f, 1f), personMask)
        }

        val hasFaceMakeup =
            config.lipIntensity > 0.02f ||
                config.eyeshadowIntensity > 0.02f ||
                config.eyelinerIntensity > 0.02f ||
                config.aegyoSalIntensity > 0.02f ||
                config.lensIntensity > 0.02f ||
                config.browIntensity > 0.02f ||
                config.blushIntensity > 0.02f ||
                config.contourIntensity > 0.02f ||
                config.highlightIntensity > 0.02f ||
                config.decorIntensity > 0.02f

        if (!hasFaceMakeup) return out

        for (face in faces) {
            val box = face.boundingBox
            val faceW = box.width().toFloat().coerceAtLeast(60f)
            val faceH = box.height().toFloat().coerceAtLeast(60f)
            val faceCx = box.exactCenterX()

            val roiLeft = max(0, (box.left - faceW * 0.25f).toInt())
            val roiTop = max(0, (box.top - faceH * 0.25f).toInt())
            val roiRight = min(imgW, (box.right + faceW * 0.25f).toInt())
            val roiBottom = min(imgH, (box.bottom + faceH * 0.25f).toInt())
            val roiW = roiRight - roiLeft
            val roiH = roiBottom - roiTop
            if (roiW <= 4 || roiH <= 4) continue

            val softLightBmp = Bitmap.createBitmap(roiW, roiH, Bitmap.Config.ARGB_8888)
            val multiplyBmp = Bitmap.createBitmap(roiW, roiH, Bitmap.Config.ARGB_8888)
            val screenBmp = Bitmap.createBitmap(roiW, roiH, Bitmap.Config.ARGB_8888)

            try {
                val slCanvas = Canvas(softLightBmp).apply {
                    translate(-roiLeft.toFloat(), -roiTop.toFloat())
                }
                val mulCanvas = Canvas(multiplyBmp).apply {
                    translate(-roiLeft.toFloat(), -roiTop.toFloat())
                }
                val scrCanvas = Canvas(screenBmp).apply {
                    translate(-roiLeft.toFloat(), -roiTop.toFloat())
                }

                // 1. Contour 3D (Multiply layer)
                if (config.contourIntensity > 0.02f) {
                    drawContour(mulCanvas, face, faceW, faceH, config.contourIntensity.coerceIn(0f, 1f))
                }

                // 2. Blush (Soft-Light layer)
                if (config.blushIntensity > 0.02f) {
                    drawBlush(slCanvas, face, faceW, faceH, faceCx, config.blushStyle, config.blushIntensity.coerceIn(0f, 1f))
                }

                // 3. Highlighter 3D (Screen layer)
                if (config.highlightIntensity > 0.02f) {
                    drawHighlighter(scrCanvas, face, faceW, faceH, faceCx, config.highlightIntensity.coerceIn(0f, 1f))
                }

                // 4. Eyes: Eyeshadow, Aegyo-sal, Lens & Catchlight, Eyeliner & Lashes
                val eyeInfos = collectEyeInfos(face, faceW, faceCx)
                if (config.eyeshadowIntensity > 0.02f) {
                    drawEyeshadow(slCanvas, eyeInfos, config.eyeshadowColor, config.eyeshadowIntensity.coerceIn(0f, 1f))
                }
                if (config.aegyoSalIntensity > 0.02f) {
                    drawAegyoSal(mulCanvas, scrCanvas, eyeInfos, config.aegyoSalIntensity.coerceIn(0f, 1f))
                }
                if (config.lensIntensity > 0.02f) {
                    drawLensAndCatchlight(
                        slCanvas = slCanvas,
                        mulCanvas = mulCanvas,
                        scrCanvas = scrCanvas,
                        eyes = eyeInfos,
                        lensColor = config.lensColor,
                        catchlightOnly = config.lensCatchlightOnly,
                        intensity = config.lensIntensity.coerceIn(0f, 1f)
                    )
                }
                if (config.eyelinerIntensity > 0.02f) {
                    drawEyelinerAndLashes(mulCanvas, eyeInfos, config.eyelinerIntensity.coerceIn(0f, 1f))
                }

                // 5. Eyebrows (Multiply layer)
                if (config.browIntensity > 0.02f) {
                    drawEyebrows(mulCanvas, face, faceW, faceCx, config.browColor, config.browIntensity.coerceIn(0f, 1f))
                }

                // 6. Lips (Soft-Light + Screen gloss)
                if (config.lipIntensity > 0.02f) {
                    drawLips(
                        slCanvas = slCanvas,
                        scrCanvas = scrCanvas,
                        face = face,
                        faceW = faceW,
                        faceH = faceH,
                        lipColor = config.lipColor,
                        finish = config.lipFinish,
                        intensity = config.lipIntensity.coerceIn(0f, 1f)
                    )
                }

                // 7. Decor (Freckles / Beauty Mark / Kira Bling)
                if (config.decorIntensity > 0.02f) {
                    drawDecor(
                        mulCanvas = mulCanvas,
                        scrCanvas = scrCanvas,
                        face = face,
                        eyeInfos = eyeInfos,
                        faceW = faceW,
                        faceH = faceH,
                        faceCx = faceCx,
                        decorStyle = config.decorStyle,
                        intensity = config.decorIntensity.coerceIn(0f, 1f)
                    )
                }

                // Blend 3 ROI layers into out
                blendRoiLayers(out, roiLeft, roiTop, roiW, roiH, softLightBmp, multiplyBmp, screenBmp)
            } finally {
                softLightBmp.recycle()
                multiplyBmp.recycle()
                screenBmp.recycle()
            }
        }

        return out
    }

    // ==================== EYE GEOMETRY HELPER ====================

    private data class EyeGeometry(
        val polygonPath: Path,
        val upperArc: List<PointF>,
        val lowerArc: List<PointF>,
        val innerCorner: PointF,
        val outerCorner: PointF,
        val outSign: Float,
        val center: PointF,
        val eyeW: Float,
        val eyeH: Float
    )

    private fun collectEyeInfos(face: Face, faceW: Float, faceCx: Float): List<EyeGeometry> {
        val result = ArrayList<EyeGeometry>(2)
        val eyeSpecs = listOf(
            FaceContour.LEFT_EYE to FaceLandmark.LEFT_EYE,
            FaceContour.RIGHT_EYE to FaceLandmark.RIGHT_EYE
        )

        for ((contourType, landmarkType) in eyeSpecs) {
            val pts = face.getContour(contourType)?.points
            if (!pts.isNullOrEmpty() && pts.size >= 4) {
                val innerCorner = pts.minByOrNull { abs(it.x - faceCx) }!!
                val outerCorner = pts.maxByOrNull { abs(it.x - faceCx) }!!
                val outSign = if (outerCorner.x >= faceCx) 1f else -1f

                val eyeW = hypot(
                    (outerCorner.x - innerCorner.x).toDouble(),
                    (outerCorner.y - innerCorner.y).toDouble()
                ).toFloat().coerceAtLeast(faceW * 0.08f)
                val minY = pts.minOf { it.y }
                val maxY = pts.maxOf { it.y }
                val eyeH = (maxY - minY).coerceAtLeast(eyeW * 0.25f)

                var sumX = 0f
                var sumY = 0f
                val poly = Path()
                poly.moveTo(pts[0].x, pts[0].y)
                for (i in pts.indices) {
                    val p = pts[i]
                    sumX += p.x
                    sumY += p.y
                    if (i > 0) poly.lineTo(p.x, p.y)
                }
                poly.close()
                val center = PointF(sumX / pts.size, sumY / pts.size)

                // Split contour into upper and lower arcs geometrically relative to inner->outer axis
                val dxAxis = outerCorner.x - innerCorner.x
                val dyAxis = outerCorner.y - innerCorner.y
                val upperList = ArrayList<PointF>()
                val lowerList = ArrayList<PointF>()

                for (p in pts) {
                    val t = if (abs(dxAxis) > 0.5f) (p.x - innerCorner.x) / dxAxis else 0.5f
                    val axisY = innerCorner.y + dyAxis * t
                    if (p.y <= axisY + 0.5f) {
                        upperList.add(p)
                    }
                    if (p.y >= axisY - 0.5f) {
                        lowerList.add(p)
                    }
                }
                val upperSorted = upperList.sortedBy { abs(it.x - innerCorner.x) }
                val lowerSorted = lowerList.sortedBy { abs(it.x - innerCorner.x) }

                result.add(
                    EyeGeometry(
                        polygonPath = poly,
                        upperArc = if (upperSorted.size >= 2) upperSorted else listOf(innerCorner, PointF(center.x, minY), outerCorner),
                        lowerArc = if (lowerSorted.size >= 2) lowerSorted else listOf(innerCorner, PointF(center.x, maxY), outerCorner),
                        innerCorner = innerCorner,
                        outerCorner = outerCorner,
                        outSign = outSign,
                        center = center,
                        eyeW = eyeW,
                        eyeH = eyeH
                    )
                )
            } else {
                val lm = face.getLandmark(landmarkType)?.position ?: continue
                val outSign = if (lm.x >= faceCx) 1f else -1f
                val eyeW = faceW * 0.19f
                val eyeH = eyeW * 0.42f
                val inner = PointF(lm.x - outSign * eyeW * 0.5f, lm.y)
                val outer = PointF(lm.x + outSign * eyeW * 0.5f, lm.y)
                val topMid = PointF(lm.x, lm.y - eyeH * 0.5f)
                val botMid = PointF(lm.x, lm.y + eyeH * 0.48f)
                val poly = Path().apply {
                    moveTo(inner.x, inner.y)
                    quadTo(topMid.x, topMid.y - eyeH * 0.18f, outer.x, outer.y)
                    quadTo(botMid.x, botMid.y + eyeH * 0.16f, inner.x, inner.y)
                    close()
                }
                result.add(
                    EyeGeometry(
                        polygonPath = poly,
                        upperArc = listOf(inner, PointF((inner.x + lm.x) * 0.5f, lm.y - eyeH * 0.38f), topMid, PointF((outer.x + lm.x) * 0.5f, lm.y - eyeH * 0.38f), outer),
                        lowerArc = listOf(inner, PointF((inner.x + lm.x) * 0.5f, lm.y + eyeH * 0.34f), botMid, PointF((outer.x + lm.x) * 0.5f, lm.y + eyeH * 0.34f), outer),
                        innerCorner = inner,
                        outerCorner = outer,
                        outSign = outSign,
                        center = PointF(lm.x, lm.y),
                        eyeW = eyeW,
                        eyeH = eyeH
                    )
                )
            }
        }
        return result
    }

    // ==================== INDIVIDUAL MAKEUP LAYERS ====================

    private fun drawLips(
        slCanvas: Canvas,
        scrCanvas: Canvas,
        face: Face,
        faceW: Float,
        faceH: Float,
        lipColor: Int,
        finish: LipFinish,
        intensity: Float
    ) {
        val upperTop = face.getContour(FaceContour.UPPER_LIP_TOP)?.points
        val upperBottom = face.getContour(FaceContour.UPPER_LIP_BOTTOM)?.points
        val lowerTop = face.getContour(FaceContour.LOWER_LIP_TOP)?.points
        val lowerBottom = face.getContour(FaceContour.LOWER_LIP_BOTTOM)?.points

        val upperPath: Path
        val lowerPath: Path
        val innerSeamPts: List<PointF>
        val lowerCenter: PointF
        val upperCenter: PointF
        val lipW: Float

        if (!upperTop.isNullOrEmpty() && !upperBottom.isNullOrEmpty() &&
            !lowerTop.isNullOrEmpty() && !lowerBottom.isNullOrEmpty()
        ) {
            upperPath = buildClosedContourPath(upperTop, upperBottom)
            lowerPath = buildClosedContourPath(lowerTop, lowerBottom)
            innerSeamPts = upperBottom
            val minX = min(upperTop.minOf { it.x }, lowerBottom.minOf { it.x })
            val maxX = max(upperTop.maxOf { it.x }, lowerBottom.maxOf { it.x })
            lipW = (maxX - minX).coerceAtLeast(faceW * 0.22f)
            upperCenter = averagePoint(upperTop)
            val lTopMid = lowerTop[lowerTop.size / 2]
            val lBotMid = lowerBottom[lowerBottom.size / 2]
            lowerCenter = PointF((lTopMid.x + lBotMid.x) * 0.5f, (lTopMid.y + lBotMid.y) * 0.5f)
        } else {
            val mLeft = face.getLandmark(FaceLandmark.MOUTH_LEFT)?.position
            val mRight = face.getLandmark(FaceLandmark.MOUTH_RIGHT)?.position
            val mBottom = face.getLandmark(FaceLandmark.MOUTH_BOTTOM)?.position
            if (mLeft == null || mRight == null || mBottom == null) return

            val mCx = (mLeft.x + mRight.x) * 0.5f
            val mCy = (mLeft.y + mRight.y) * 0.5f
            lipW = abs(mRight.x - mLeft.x).coerceAtLeast(faceW * 0.22f)
            val lipH = abs(mBottom.y - mCy).coerceAtLeast(faceH * 0.04f)

            upperPath = Path().apply {
                moveTo(mLeft.x, mLeft.y)
                quadTo(mCx, mCy - lipH * 0.85f, mRight.x, mRight.y)
                quadTo(mCx, mCy + lipH * 0.08f, mLeft.x, mLeft.y)
                close()
            }
            lowerPath = Path().apply {
                moveTo(mLeft.x, mLeft.y)
                quadTo(mCx, mCy + lipH * 0.08f, mRight.x, mRight.y)
                quadTo(mCx, mBottom.y + lipH * 0.12f, mLeft.x, mLeft.y)
                close()
            }
            innerSeamPts = listOf(mLeft, PointF(mCx, mCy), mRight)
            upperCenter = PointF(mCx, mCy - lipH * 0.45f)
            lowerCenter = PointF(mCx, (mCy + mBottom.y) * 0.5f)
        }

        val r = Color.red(lipColor)
        val g = Color.green(lipColor)
        val b = Color.blue(lipColor)
        val blurR = (faceW * 0.012f).coerceAtLeast(1.5f)

        when (finish) {
            LipFinish.MATTE -> {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb((intensity * 215f).toInt().coerceIn(0, 230), r, g, b)
                    style = Paint.Style.FILL
                    maskFilter = BlurMaskFilter(blurR, BlurMaskFilter.Blur.NORMAL)
                }
                slCanvas.drawPath(upperPath, paint)
                slCanvas.drawPath(lowerPath, paint)
            }

            LipFinish.GRADIENT -> {
                // Soft outer sheer base
                val basePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb((intensity * 85f).toInt().coerceIn(0, 110), r, g, b)
                    style = Paint.Style.FILL
                    maskFilter = BlurMaskFilter(blurR * 1.4f, BlurMaskFilter.Blur.NORMAL)
                }
                slCanvas.drawPath(upperPath, basePaint)
                slCanvas.drawPath(lowerPath, basePaint)

                // Deep inner lip seam clipped to lip polygons
                val seamPath = Path()
                if (innerSeamPts.isNotEmpty()) {
                    seamPath.moveTo(innerSeamPts[0].x, innerSeamPts[0].y)
                    for (i in 1 until innerSeamPts.size) {
                        seamPath.lineTo(innerSeamPts[i].x, innerSeamPts[i].y)
                    }
                }
                val seamStrokeW = (faceH * 0.048f).coerceAtLeast(5f)
                val innerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb((intensity * 230f).toInt().coerceIn(0, 240), r, g, b)
                    style = Paint.Style.STROKE
                    strokeWidth = seamStrokeW
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    maskFilter = BlurMaskFilter((seamStrokeW * 0.55f).coerceAtLeast(2f), BlurMaskFilter.Blur.NORMAL)
                }
                val combinedLip = Path().apply {
                    addPath(upperPath)
                    addPath(lowerPath)
                }
                slCanvas.save()
                slCanvas.clipPath(combinedLip)
                slCanvas.drawPath(seamPath, innerPaint)
                slCanvas.restore()
            }

            LipFinish.GLOSS -> {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb((intensity * 195f).toInt().coerceIn(0, 215), r, g, b)
                    style = Paint.Style.FILL
                    maskFilter = BlurMaskFilter(blurR, BlurMaskFilter.Blur.NORMAL)
                }
                slCanvas.drawPath(upperPath, paint)
                slCanvas.drawPath(lowerPath, paint)

                // Specular lip gloss highlights on Screen layer
                val combinedLip = Path().apply {
                    addPath(upperPath)
                    addPath(lowerPath)
                }
                val glossColor = Color.argb((intensity * 165f).toInt().coerceIn(0, 185), 255, 236, 242)
                val glossR = (lipW * 0.24f).coerceAtLeast(8f)
                scrCanvas.save()
                scrCanvas.clipPath(combinedLip)

                scrCanvas.save()
                scrCanvas.translate(lowerCenter.x, lowerCenter.y)
                scrCanvas.scale(glossR, glossR * 0.36f)
                val lowerGlossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        0f, 0f, 1f,
                        intArrayOf(glossColor, transparentOf(glossColor)),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                scrCanvas.drawCircle(0f, 0f, 1f, lowerGlossPaint)
                scrCanvas.restore()

                // Soft Cupid's bow specular accent
                val bowColor = Color.argb((intensity * 105f).toInt().coerceIn(0, 130), 255, 240, 244)
                scrCanvas.save()
                scrCanvas.translate(upperCenter.x, upperCenter.y)
                scrCanvas.scale(glossR * 0.55f, glossR * 0.22f)
                val upperGlossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        0f, 0f, 1f,
                        intArrayOf(bowColor, transparentOf(bowColor)),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP
                    )
                }
                scrCanvas.drawCircle(0f, 0f, 1f, upperGlossPaint)
                scrCanvas.restore()

                scrCanvas.restore()
            }
        }
    }

    private fun drawEyeshadow(
        slCanvas: Canvas,
        eyes: List<EyeGeometry>,
        eyeshadowColor: Int,
        intensity: Float
    ) {
        val r = Color.red(eyeshadowColor)
        val g = Color.green(eyeshadowColor)
        val b = Color.blue(eyeshadowColor)
        val peakColor = Color.argb((intensity * 175f).toInt().coerceIn(0, 200), r, g, b)
        val clearColor = transparentOf(peakColor)

        for (eye in eyes) {
            if (eye.upperArc.size < 2) continue
            val lidLift = eye.eyeH * 0.92f
            val wingX = eye.outerCorner.x + eye.outSign * eye.eyeW * 0.22f
            val wingY = eye.outerCorner.y - eye.eyeH * 0.14f

            val shadowPath = Path()
            val first = eye.upperArc.first()
            shadowPath.moveTo(first.x, first.y)
            for (i in 1 until eye.upperArc.size) {
                val p = eye.upperArc[i]
                shadowPath.lineTo(p.x, p.y)
            }
            shadowPath.lineTo(wingX, wingY)
            for (i in eye.upperArc.indices.reversed()) {
                val p = eye.upperArc[i]
                val frac = i.toFloat() / (eye.upperArc.size - 1).coerceAtLeast(1)
                val liftFactor = 0.35f + 0.65f * kotlin.math.sin(frac * Math.PI).toFloat()
                shadowPath.lineTo(p.x + eye.outSign * eye.eyeW * 0.06f * frac, p.y - lidLift * liftFactor)
            }
            shadowPath.close()

            val midUpper = eye.upperArc[eye.upperArc.size / 2]
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    midUpper.x, midUpper.y,
                    midUpper.x, midUpper.y - lidLift * 1.15f,
                    intArrayOf(peakColor, clearColor),
                    floatArrayOf(0.15f, 1f),
                    Shader.TileMode.CLAMP
                )
                maskFilter = BlurMaskFilter((eye.eyeW * 0.16f).coerceAtLeast(3f), BlurMaskFilter.Blur.NORMAL)
            }
            slCanvas.drawPath(shadowPath, paint)

            // Subtle lower outer lash-line wash
            if (eye.lowerArc.size >= 3) {
                val startIdx = (eye.lowerArc.size / 2).coerceAtLeast(1)
                val lowerPath = Path()
                lowerPath.moveTo(eye.lowerArc[startIdx].x, eye.lowerArc[startIdx].y + eye.eyeH * 0.12f)
                for (i in (startIdx + 1) until eye.lowerArc.size) {
                    val p = eye.lowerArc[i]
                    lowerPath.lineTo(p.x, p.y + eye.eyeH * 0.14f)
                }
                val lowerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb((intensity * 85f).toInt().coerceIn(0, 110), r, g, b)
                    style = Paint.Style.STROKE
                    strokeWidth = (eye.eyeH * 0.32f).coerceAtLeast(2.5f)
                    strokeCap = Paint.Cap.ROUND
                    maskFilter = BlurMaskFilter((eye.eyeH * 0.25f).coerceAtLeast(2f), BlurMaskFilter.Blur.NORMAL)
                }
                slCanvas.drawPath(lowerPath, lowerPaint)
            }
        }
    }

    private fun drawEyelinerAndLashes(
        mulCanvas: Canvas,
        eyes: List<EyeGeometry>,
        intensity: Float
    ) {
        val linerAlpha = (intensity * 215f).toInt().coerceIn(0, 235)
        val linerColor = Color.argb(linerAlpha, 30, 22, 20)

        for (eye in eyes) {
            if (eye.upperArc.size < 2) continue
            val wingX = eye.outerCorner.x + eye.outSign * eye.eyeW * 0.18f
            val wingY = eye.outerCorner.y - eye.eyeH * 0.16f

            // Draw slightly thickened upper lash line segment by segment from inner -> outer
            val n = eye.upperArc.size
            val baseW = (eye.eyeH * 0.14f).coerceIn(1.2f, 5.0f)
            val segPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = linerColor
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                maskFilter = BlurMaskFilter(0.9f, BlurMaskFilter.Blur.NORMAL)
            }
            for (i in 0 until n - 1) {
                val p0 = eye.upperArc[i]
                val p1 = eye.upperArc[i + 1]
                val frac = (i + 1).toFloat() / (n - 1).coerceAtLeast(1)
                segPaint.strokeWidth = baseW * (0.45f + 0.75f * frac)
                mulCanvas.drawLine(p0.x, p0.y, p1.x, p1.y, segPaint)
            }

            // Tapered cat-eye wing
            val wingPath = Path().apply {
                moveTo(eye.outerCorner.x, eye.outerCorner.y - baseW * 0.55f)
                lineTo(wingX, wingY)
                lineTo(eye.outerCorner.x, eye.outerCorner.y + baseW * 0.45f)
                close()
            }
            val wingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = linerColor
                style = Paint.Style.FILL
                maskFilter = BlurMaskFilter(0.8f, BlurMaskFilter.Blur.NORMAL)
            }
            mulCanvas.drawPath(wingPath, wingPaint)

            // Delicate outer lash wisps
            val lashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb((intensity * 160f).toInt().coerceIn(0, 190), 28, 20, 18)
                style = Paint.Style.STROKE
                strokeWidth = (baseW * 0.42f).coerceIn(0.9f, 2.2f)
                strokeCap = Paint.Cap.ROUND
            }
            val startIdx = (n / 2).coerceAtLeast(1)
            for (i in startIdx until n) {
                val basePt = eye.upperArc[i]
                val frac = (i - startIdx).toFloat() / (n - startIdx).coerceAtLeast(1)
                val lashLen = eye.eyeH * (0.28f + 0.24f * frac)
                val endX = basePt.x + eye.outSign * lashLen * (0.45f + 0.55f * frac)
                val endY = basePt.y - lashLen * (0.85f - 0.25f * frac)
                val ctrlX = basePt.x + eye.outSign * lashLen * 0.15f
                val ctrlY = basePt.y - lashLen * 0.55f
                val lashPath = Path().apply {
                    moveTo(basePt.x, basePt.y)
                    quadTo(ctrlX, ctrlY, endX, endY)
                }
                mulCanvas.drawPath(lashPath, lashPaint)
            }
        }
    }

    private fun drawAegyoSal(
        mulCanvas: Canvas,
        scrCanvas: Canvas,
        eyes: List<EyeGeometry>,
        intensity: Float
    ) {
        for (eye in eyes) {
            if (eye.lowerArc.size < 3) continue
            // Use middle 75% of lower eyelid arc
            val startIdx = (eye.lowerArc.size * 0.15f).toInt().coerceAtLeast(0)
            val endIdx = (eye.lowerArc.size * 0.90f).toInt().coerceIn(startIdx + 1, eye.lowerArc.lastIndex)

            val puffPath = Path()
            val shadowPath = Path()
            val puffOffset = eye.eyeH * 0.26f
            val shadowOffset = eye.eyeH * 0.58f

            for (i in startIdx..endIdx) {
                val p = eye.lowerArc[i]
                if (i == startIdx) {
                    puffPath.moveTo(p.x, p.y + puffOffset)
                    shadowPath.moveTo(p.x, p.y + shadowOffset)
                } else {
                    puffPath.lineTo(p.x, p.y + puffOffset)
                    shadowPath.lineTo(p.x, p.y + shadowOffset)
                }
            }

            // Pearl highlight band (Screen layer)
            val puffPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb((intensity * 135f).toInt().coerceIn(0, 165), 255, 242, 228)
                style = Paint.Style.STROKE
                strokeWidth = (eye.eyeH * 0.34f).coerceAtLeast(2.2f)
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                maskFilter = BlurMaskFilter((eye.eyeH * 0.22f).coerceAtLeast(1.8f), BlurMaskFilter.Blur.NORMAL)
            }
            scrCanvas.drawPath(puffPath, puffPaint)

            // Soft under-pouch crease shadow (Multiply layer)
            val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb((intensity * 70f).toInt().coerceIn(0, 95), 140, 100, 88)
                style = Paint.Style.STROKE
                strokeWidth = (eye.eyeH * 0.14f).coerceAtLeast(1.2f)
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                maskFilter = BlurMaskFilter((eye.eyeH * 0.14f).coerceAtLeast(1.2f), BlurMaskFilter.Blur.NORMAL)
            }
            mulCanvas.drawPath(shadowPath, shadowPaint)
        }
    }

    private fun drawLensAndCatchlight(
        slCanvas: Canvas,
        mulCanvas: Canvas,
        scrCanvas: Canvas,
        eyes: List<EyeGeometry>,
        lensColor: Int,
        catchlightOnly: Boolean,
        intensity: Float
    ) {
        val showIris = !catchlightOnly && lensColor != 0
        val lr = Color.red(lensColor)
        val lg = Color.green(lensColor)
        val lb = Color.blue(lensColor)

        for (eye in eyes) {
            val irisCx = eye.center.x
            val irisCy = eye.center.y
            val irisR = (eye.eyeW * 0.21f).coerceAtLeast(4f)
            val pupilR = irisR * 0.36f

            if (showIris) {
                // 1. Limbal dark edge & dark pupil center on Multiply layer (clipped!)
                mulCanvas.save()
                mulCanvas.clipPath(eye.polygonPath)
                val limbalColor = Color.argb(
                    (intensity * 155f).toInt().coerceIn(0, 185),
                    (lr * 0.25f).toInt(),
                    (lg * 0.25f).toInt(),
                    (lb * 0.25f).toInt()
                )
                val limbalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = (irisR * 0.20f).coerceAtLeast(1.2f)
                    color = limbalColor
                    maskFilter = BlurMaskFilter(1f, BlurMaskFilter.Blur.NORMAL)
                }
                mulCanvas.drawCircle(irisCx, irisCy, irisR * 0.94f, limbalPaint)

                val pupilPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = Color.argb((intensity * 175f).toInt().coerceIn(0, 205), 18, 14, 14)
                    maskFilter = BlurMaskFilter(0.8f, BlurMaskFilter.Blur.NORMAL)
                }
                mulCanvas.drawCircle(irisCx, irisCy, pupilR, pupilPaint)
                mulCanvas.restore()

                // 2. Iris color ring on Soft-Light layer (clipped!)
                slCanvas.save()
                slCanvas.clipPath(eye.polygonPath)
                val slIrisColor = Color.argb((intensity * 195f).toInt().coerceIn(0, 220), lr, lg, lb)
                val slIrisClear = transparentOf(slIrisColor)
                val slIrisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        irisCx, irisCy, irisR,
                        intArrayOf(slIrisClear, slIrisColor, slIrisColor, slIrisClear),
                        floatArrayOf(0.28f, 0.42f, 0.86f, 1.0f),
                        Shader.TileMode.CLAMP
                    )
                }
                slCanvas.drawCircle(irisCx, irisCy, irisR, slIrisPaint)
                slCanvas.restore()

                // 3. Subtle luminous iris ring on Screen layer so dark eyes reveal the lens hue (clipped!)
                scrCanvas.save()
                scrCanvas.clipPath(eye.polygonPath)
                val scrIrisColor = Color.argb(
                    (intensity * 125f).toInt().coerceIn(0, 150),
                    min(255, (lr * 1.15f).toInt()),
                    min(255, (lg * 1.15f).toInt()),
                    min(255, (lb * 1.15f).toInt())
                )
                val scrIrisClear = transparentOf(scrIrisColor)
                val scrIrisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(
                        irisCx, irisCy, irisR,
                        intArrayOf(scrIrisClear, scrIrisColor, scrIrisClear),
                        floatArrayOf(0.36f, 0.62f, 0.96f),
                        Shader.TileMode.CLAMP
                    )
                }
                scrCanvas.drawCircle(irisCx, irisCy, irisR, scrIrisPaint)
                scrCanvas.restore()
            }

            // 4. Two crisp white catchlight dots in upper-left quadrant of iris (clipped!)
            scrCanvas.save()
            scrCanvas.clipPath(eye.polygonPath)

            val c1X = irisCx - irisR * 0.34f
            val c1Y = irisCy - irisR * 0.34f
            val c1R = (irisR * 0.21f).coerceAtLeast(1.4f)
            val c1Color = Color.argb((intensity * 235f).toInt().coerceIn(0, 245), 255, 255, 255)
            val c1Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    c1X, c1Y, c1R * 1.35f,
                    intArrayOf(c1Color, c1Color, transparentOf(c1Color)),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            scrCanvas.drawCircle(c1X, c1Y, c1R * 1.35f, c1Paint)

            val c2X = irisCx - irisR * 0.12f
            val c2Y = irisCy - irisR * 0.52f
            val c2R = (irisR * 0.11f).coerceAtLeast(0.9f)
            val c2Color = Color.argb((intensity * 195f).toInt().coerceIn(0, 215), 255, 255, 255)
            val c2Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    c2X, c2Y, c2R * 1.3f,
                    intArrayOf(c2Color, transparentOf(c2Color)),
                    floatArrayOf(0.4f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            scrCanvas.drawCircle(c2X, c2Y, c2R * 1.3f, c2Paint)

            scrCanvas.restore()
        }
    }

    private fun drawEyebrows(
        mulCanvas: Canvas,
        face: Face,
        faceW: Float,
        faceCx: Float,
        browColor: Int,
        intensity: Float
    ) {
        val r = Color.red(browColor)
        val g = Color.green(browColor)
        val b = Color.blue(browColor)
        val tailAlpha = (intensity * 155f).toInt().coerceIn(0, 185)
        val headAlpha = (tailAlpha * 0.42f).toInt()
        val blurR = (faceW * 0.012f).coerceAtLeast(1.5f)

        val browPairs = listOf(
            FaceContour.LEFT_EYEBROW_TOP to FaceContour.LEFT_EYEBROW_BOTTOM,
            FaceContour.RIGHT_EYEBROW_TOP to FaceContour.RIGHT_EYEBROW_BOTTOM
        )

        for ((topType, bottomType) in browPairs) {
            val topPts = face.getContour(topType)?.points
            val botPts = face.getContour(bottomType)?.points
            if (topPts.isNullOrEmpty() || topPts.size < 2) continue

            val innerPt = topPts.minByOrNull { abs(it.x - faceCx) }!!
            val outerPt = topPts.maxByOrNull { abs(it.x - faceCx) }!!

            val grad = LinearGradient(
                innerPt.x, innerPt.y,
                outerPt.x, outerPt.y,
                intArrayOf(
                    Color.argb(headAlpha, r, g, b),
                    Color.argb(tailAlpha, r, g, b)
                ),
                floatArrayOf(0f, 0.72f),
                Shader.TileMode.CLAMP
            )

            if (!botPts.isNullOrEmpty()) {
                val path = buildClosedContourPath(topPts, botPts)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = grad
                    style = Paint.Style.FILL
                    maskFilter = BlurMaskFilter(blurR, BlurMaskFilter.Blur.NORMAL)
                }
                mulCanvas.drawPath(path, paint)
            } else {
                val path = Path().apply {
                    moveTo(topPts[0].x, topPts[0].y)
                    for (i in 1 until topPts.size) lineTo(topPts[i].x, topPts[i].y)
                }
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = grad
                    style = Paint.Style.STROKE
                    strokeWidth = (faceW * 0.026f).coerceAtLeast(3.5f)
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    maskFilter = BlurMaskFilter(blurR, BlurMaskFilter.Blur.NORMAL)
                }
                mulCanvas.drawPath(path, paint)
            }
        }
    }

    private fun drawBlush(
        slCanvas: Canvas,
        face: Face,
        faceW: Float,
        faceH: Float,
        faceCx: Float,
        blushStyle: BlushStyle,
        intensity: Float
    ) {
        val r = Color.red(blushStyle.color)
        val g = Color.green(blushStyle.color)
        val b = Color.blue(blushStyle.color)
        val alpha = (intensity * 135f).toInt().coerceIn(0, 165)
        val centerColor = Color.argb(alpha, r, g, b)
        val midColor = Color.argb((alpha * 0.52f).toInt(), r, g, b)
        val clearColor = transparentOf(centerColor)

        if (blushStyle.highDrunk) {
            // Douyin high blush directly beneath under-eyes + subtle nose-bridge wash
            val eyeSpecs = listOf(
                FaceContour.LEFT_EYE to FaceLandmark.LEFT_EYE,
                FaceContour.RIGHT_EYE to FaceLandmark.RIGHT_EYE
            )
            val eyeYList = ArrayList<Float>(2)
            for ((contourType, lmType) in eyeSpecs) {
                val pts = face.getContour(contourType)?.points
                val cx: Float
                val botY: Float
                val eyeH: Float
                if (!pts.isNullOrEmpty()) {
                    cx = pts.map { it.x }.average().toFloat()
                    botY = pts.maxOf { it.y }
                    eyeH = (botY - pts.minOf { it.y }).coerceAtLeast(faceH * 0.04f)
                } else {
                    val lm = face.getLandmark(lmType)?.position ?: continue
                    cx = lm.x
                    eyeH = faceH * 0.05f
                    botY = lm.y + eyeH * 0.5f
                }
                val outSign = if (cx >= faceCx) 1f else -1f
                val bx = cx + outSign * faceW * 0.03f
                val by = botY + eyeH * 1.15f
                eyeYList.add(by)
                drawEllipticalGradient(
                    canvas = slCanvas,
                    cx = bx,
                    cy = by,
                    rx = faceW * 0.17f,
                    ry = faceH * 0.085f,
                    angleDeg = outSign * -10f,
                    colors = intArrayOf(centerColor, midColor, clearColor),
                    stops = floatArrayOf(0f, 0.48f, 1f)
                )
            }
            if (eyeYList.isNotEmpty()) {
                val bridgeY = eyeYList.average().toFloat() - faceH * 0.015f
                val bridgeColor = Color.argb((alpha * 0.45f).toInt(), r, g, b)
                drawEllipticalGradient(
                    canvas = slCanvas,
                    cx = faceCx,
                    cy = bridgeY,
                    rx = faceW * 0.11f,
                    ry = faceH * 0.045f,
                    angleDeg = 0f,
                    colors = intArrayOf(bridgeColor, transparentOf(bridgeColor)),
                    stops = floatArrayOf(0f, 1f)
                )
            }
        } else {
            val leftCheek = face.getLandmark(FaceLandmark.LEFT_CHEEK)?.position
            val rightCheek = face.getLandmark(FaceLandmark.RIGHT_CHEEK)?.position
            val box = face.boundingBox
            val pts = if (leftCheek != null || rightCheek != null) {
                listOfNotNull(leftCheek, rightCheek)
            } else {
                listOf(
                    PointF(box.left + faceW * 0.27f, box.top + faceH * 0.58f),
                    PointF(box.right - faceW * 0.27f, box.top + faceH * 0.58f)
                )
            }
            for (pt in pts) {
                val outSign = if (pt.x >= faceCx) 1f else -1f
                drawEllipticalGradient(
                    canvas = slCanvas,
                    cx = pt.x,
                    cy = pt.y,
                    rx = faceW * 0.19f,
                    ry = faceH * 0.115f,
                    angleDeg = outSign * -18f,
                    colors = intArrayOf(centerColor, midColor, clearColor),
                    stops = floatArrayOf(0f, 0.45f, 1f)
                )
            }
        }
    }

    private fun drawContour(
        mulCanvas: Canvas,
        face: Face,
        faceW: Float,
        faceH: Float,
        intensity: Float
    ) {
        val box = face.boundingBox
        val cx = box.exactCenterX()
        val contourAlpha = (intensity * 92f).toInt().coerceIn(0, 120)
        val contourColor = Color.argb(contourAlpha, 107, 78, 66)

        // 1. Nose bridge sides & under-tip shadow
        val bridgePts = face.getContour(FaceContour.NOSE_BRIDGE)?.points
        val noseBottomPts = face.getContour(FaceContour.NOSE_BOTTOM)?.points
        val nosePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = contourColor
            style = Paint.Style.STROKE
            strokeWidth = (faceW * 0.036f).coerceAtLeast(3.5f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            maskFilter = BlurMaskFilter((faceW * 0.032f).coerceAtLeast(3f), BlurMaskFilter.Blur.NORMAL)
        }

        val noseOffset = faceW * 0.055f
        if (!bridgePts.isNullOrEmpty() && bridgePts.size >= 2) {
            val leftBridge = Path()
            val rightBridge = Path()
            leftBridge.moveTo(bridgePts[0].x - noseOffset, bridgePts[0].y)
            rightBridge.moveTo(bridgePts[0].x + noseOffset, bridgePts[0].y)
            for (i in 1 until bridgePts.size) {
                leftBridge.lineTo(bridgePts[i].x - noseOffset, bridgePts[i].y)
                rightBridge.lineTo(bridgePts[i].x + noseOffset, bridgePts[i].y)
            }
            mulCanvas.drawPath(leftBridge, nosePaint)
            mulCanvas.drawPath(rightBridge, nosePaint)
        } else {
            val topY = box.top + faceH * 0.36f
            val tipY = face.getLandmark(FaceLandmark.NOSE_BASE)?.position?.y ?: (box.top + faceH * 0.56f)
            mulCanvas.drawLine(cx - noseOffset, topY, cx - noseOffset, tipY, nosePaint)
            mulCanvas.drawLine(cx + noseOffset, topY, cx + noseOffset, tipY, nosePaint)
        }

        val tipPt = noseBottomPts?.let { it[it.size / 2] }
            ?: face.getLandmark(FaceLandmark.NOSE_BASE)?.position
        if (tipPt != null) {
            val tipColor = Color.argb((contourAlpha * 0.85f).toInt(), 107, 78, 66)
            drawEllipticalGradient(
                canvas = mulCanvas,
                cx = tipPt.x,
                cy = tipPt.y + faceH * 0.025f,
                rx = faceW * 0.075f,
                ry = faceH * 0.028f,
                angleDeg = 0f,
                colors = intArrayOf(tipColor, transparentOf(tipColor)),
                stops = floatArrayOf(0f, 1f)
            )
        }

        // 2. Outer cheekbone hollow & jawline contour along FaceContour.FACE
        val jawPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((intensity * 82f).toInt().coerceIn(0, 110), 102, 74, 62)
            style = Paint.Style.STROKE
            strokeWidth = (faceW * 0.068f).coerceAtLeast(6f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            maskFilter = BlurMaskFilter((faceW * 0.045f).coerceAtLeast(5f), BlurMaskFilter.Blur.NORMAL)
        }

        val facePts = face.getContour(FaceContour.FACE)?.points
        if (!facePts.isNullOrEmpty() && facePts.size >= 10) {
            val minJawY = box.top + faceH * 0.44f
            val maxJawY = box.bottom - faceH * 0.07f
            val leftJaw = facePts.filter { it.x < cx - faceW * 0.14f && it.y in minJawY..maxJawY }
                .sortedBy { it.y }
            val rightJaw = facePts.filter { it.x > cx + faceW * 0.14f && it.y in minJawY..maxJawY }
                .sortedBy { it.y }

            if (leftJaw.size >= 2) {
                val lp = Path().apply {
                    moveTo(leftJaw[0].x + faceW * 0.02f, leftJaw[0].y)
                    for (i in 1 until leftJaw.size) lineTo(leftJaw[i].x + faceW * 0.02f, leftJaw[i].y)
                }
                mulCanvas.drawPath(lp, jawPaint)
            }
            if (rightJaw.size >= 2) {
                val rp = Path().apply {
                    moveTo(rightJaw[0].x - faceW * 0.02f, rightJaw[0].y)
                    for (i in 1 until rightJaw.size) lineTo(rightJaw[i].x - faceW * 0.02f, rightJaw[i].y)
                }
                mulCanvas.drawPath(rp, jawPaint)
            }
        }
    }

    private fun drawHighlighter(
        scrCanvas: Canvas,
        face: Face,
        faceW: Float,
        faceH: Float,
        faceCx: Float,
        intensity: Float
    ) {
        val box = face.boundingBox
        val hlAlpha = (intensity * 115f).toInt().coerceIn(0, 145)
        val hlColor = Color.argb(hlAlpha, 255, 246, 232)
        val hlClear = transparentOf(hlColor)

        // 1. Nose bridge thin specular strip
        val bridgePts = face.getContour(FaceContour.NOSE_BRIDGE)?.points
        val stripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb((intensity * 95f).toInt().coerceIn(0, 125), 255, 248, 236)
            style = Paint.Style.STROKE
            strokeWidth = (faceW * 0.024f).coerceAtLeast(2.5f)
            strokeCap = Paint.Cap.ROUND
            maskFilter = BlurMaskFilter((faceW * 0.020f).coerceAtLeast(2f), BlurMaskFilter.Blur.NORMAL)
        }
        if (!bridgePts.isNullOrEmpty() && bridgePts.size >= 2) {
            val p = Path().apply {
                moveTo(bridgePts[0].x, bridgePts[0].y)
                for (i in 1 until bridgePts.size) lineTo(bridgePts[i].x, bridgePts[i].y)
            }
            scrCanvas.drawPath(p, stripPaint)
        } else {
            scrCanvas.drawLine(faceCx, box.top + faceH * 0.36f, faceCx, box.top + faceH * 0.54f, stripPaint)
        }

        // 2. Nose tip dot
        val noseBottom = face.getContour(FaceContour.NOSE_BOTTOM)?.points
        val tipPt = noseBottom?.let { it[it.size / 2] }
            ?: face.getLandmark(FaceLandmark.NOSE_BASE)?.position
        if (tipPt != null) {
            val tipR = (faceW * 0.048f).coerceAtLeast(4f)
            val tipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(
                    tipPt.x, tipPt.y - faceH * 0.015f, tipR,
                    intArrayOf(hlColor, hlClear),
                    floatArrayOf(0f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            scrCanvas.drawCircle(tipPt.x, tipPt.y - faceH * 0.015f, tipR, tipPaint)
        }

        // 3. C-zone high cheekbones
        val leftCheek = face.getLandmark(FaceLandmark.LEFT_CHEEK)?.position
        val rightCheek = face.getLandmark(FaceLandmark.RIGHT_CHEEK)?.position
        val cZones = if (leftCheek != null || rightCheek != null) {
            listOfNotNull(leftCheek, rightCheek).map { pt ->
                val outSign = if (pt.x >= faceCx) 1f else -1f
                PointF(pt.x + outSign * faceW * 0.06f, pt.y - faceH * 0.07f)
            }
        } else {
            listOf(
                PointF(box.left + faceW * 0.22f, box.top + faceH * 0.50f),
                PointF(box.right - faceW * 0.22f, box.top + faceH * 0.50f)
            )
        }
        for (pt in cZones) {
            val outSign = if (pt.x >= faceCx) 1f else -1f
            drawEllipticalGradient(
                canvas = scrCanvas,
                cx = pt.x,
                cy = pt.y,
                rx = faceW * 0.11f,
                ry = faceH * 0.048f,
                angleDeg = outSign * -22f,
                colors = intArrayOf(hlColor, hlClear),
                stops = floatArrayOf(0f, 1f)
            )
        }

        // 4. Cupid's bow & chin center
        val upperLipTop = face.getContour(FaceContour.UPPER_LIP_TOP)?.points
        val cupidPt = if (!upperLipTop.isNullOrEmpty()) {
            upperLipTop[upperLipTop.size / 2]
        } else {
            PointF(faceCx, box.top + faceH * 0.72f)
        }
        drawEllipticalGradient(
            canvas = scrCanvas,
            cx = cupidPt.x,
            cy = cupidPt.y - faceH * 0.012f,
            rx = faceW * 0.065f,
            ry = faceH * 0.022f,
            angleDeg = 0f,
            colors = intArrayOf(hlColor, hlClear),
            stops = floatArrayOf(0f, 1f)
        )

        val chinY = face.getLandmark(FaceLandmark.MOUTH_BOTTOM)?.position?.y?.plus(faceH * 0.065f)
            ?: (box.bottom - faceH * 0.08f)
        drawEllipticalGradient(
            canvas = scrCanvas,
            cx = faceCx,
            cy = chinY,
            rx = faceW * 0.085f,
            ry = faceH * 0.036f,
            angleDeg = 0f,
            colors = intArrayOf(hlColor, hlClear),
            stops = floatArrayOf(0f, 1f)
        )
    }

    private fun drawDecor(
        mulCanvas: Canvas,
        scrCanvas: Canvas,
        face: Face,
        eyeInfos: List<EyeGeometry>,
        faceW: Float,
        faceH: Float,
        faceCx: Float,
        decorStyle: DecorStyle,
        intensity: Float
    ) {
        val box = face.boundingBox
        when (decorStyle) {
            DecorStyle.FRECKLES -> {
                // Deterministic PRNG based on face bounds so dragging sliders never flickers
                val seed = (box.left.toLong() * 73856093L) xor
                    (box.top.toLong() * 19349663L) xor
                    (box.width().toLong() * 83492791L)
                val rng = java.util.Random(seed)
                val baseY = face.getLandmark(FaceLandmark.NOSE_BASE)?.position?.y?.minus(faceH * 0.04f)
                    ?: (box.top + faceH * 0.54f)

                val count = 28
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    maskFilter = BlurMaskFilter(0.9f, BlurMaskFilter.Blur.NORMAL)
                }
                for (i in 0 until count) {
                    val fx = faceCx + (rng.nextFloat() * 2f - 1f) * faceW * 0.28f
                    val arch = abs(fx - faceCx) / (faceW * 0.28f)
                    val fy = baseY + (rng.nextFloat() * 2f - 1f) * faceH * 0.055f + arch * faceH * 0.025f
                    val fr = faceW * (0.0045f + rng.nextFloat() * 0.0045f)
                    val a = ((0.45f + rng.nextFloat() * 0.55f) * intensity * 145f).toInt().coerceIn(0, 175)
                    paint.color = Color.argb(a, 122, 70, 43)
                    mulCanvas.drawCircle(fx, fy, fr, paint)
                }
            }

            DecorStyle.BEAUTY_MARK -> {
                // Place a natural mole below the outer corner of the viewer-right eye (or first eye)
                val targetEye = eyeInfos.maxByOrNull { it.center.x } ?: return
                val mx = targetEye.outerCorner.x - targetEye.outSign * targetEye.eyeW * 0.14f
                val my = targetEye.outerCorner.y + targetEye.eyeH * 0.88f
                val mr = (faceW * 0.0085f).coerceIn(1.5f, 4.5f)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb((intensity * 215f).toInt().coerceIn(0, 230), 38, 24, 20)
                    style = Paint.Style.FILL
                    maskFilter = BlurMaskFilter(0.8f, BlurMaskFilter.Blur.NORMAL)
                }
                mulCanvas.drawCircle(mx, my, mr, paint)
            }

            DecorStyle.KIRA_BLING -> {
                val starColor = Color.argb((intensity * 235f).toInt().coerceIn(0, 248), 255, 250, 236)
                val glowColor = Color.argb((intensity * 130f).toInt().coerceIn(0, 150), 255, 235, 195)
                for (eye in eyeInfos) {
                    val s1x = eye.outerCorner.x + eye.outSign * eye.eyeW * 0.08f
                    val s1y = eye.outerCorner.y + eye.eyeH * 0.95f
                    drawFourPointStar(scrCanvas, s1x, s1y, (faceW * 0.028f).coerceAtLeast(4f), starColor, glowColor)

                    val s2x = eye.center.x + eye.outSign * eye.eyeW * 0.16f
                    val s2y = eye.outerCorner.y + eye.eyeH * 1.45f
                    drawFourPointStar(scrCanvas, s2x, s2y, (faceW * 0.017f).coerceAtLeast(2.5f), starColor, glowColor)
                }
            }
        }
    }

    private fun drawFourPointStar(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        starColor: Int,
        glowColor: Int
    ) {
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                cx, cy, radius * 1.15f,
                intArrayOf(glowColor, transparentOf(glowColor)),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(cx, cy, radius * 1.15f, glowPaint)

        val inner = radius * 0.22f
        val starPath = Path().apply {
            moveTo(cx, cy - radius)
            lineTo(cx + inner, cy - inner)
            lineTo(cx + radius, cy)
            lineTo(cx + inner, cy + inner)
            lineTo(cx, cy + radius)
            lineTo(cx - inner, cy + inner)
            lineTo(cx - radius, cy)
            lineTo(cx - inner, cy - inner)
            close()
        }
        val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = starColor
            style = Paint.Style.FILL
        }
        canvas.drawPath(starPath, starPaint)
    }

    // ==================== HAIR DYE ====================

    private fun applyHairDye(
        out: Bitmap,
        faces: List<Face>,
        hairColor: Int,
        intensity: Float,
        personMask: FloatArray?
    ) {
        val imgW = out.width
        val imgH = out.height
        val tR = Color.red(hairColor) / 255f
        val tG = Color.green(hairColor) / 255f
        val tB = Color.blue(hairColor) / 255f
        val tLum = (0.299f * tR + 0.587f * tG + 0.114f * tB).coerceAtLeast(0.08f)

        for (face in faces) {
            val box = face.boundingBox
            val faceW = box.width().toFloat().coerceAtLeast(60f)
            val faceH = box.height().toFloat().coerceAtLeast(60f)

            val hLeft = max(0, (box.left - faceW * 0.65f).toInt())
            val hTop = max(0, (box.top - faceH * 0.85f).toInt())
            val hRight = min(imgW, (box.right + faceW * 0.65f).toInt())
            val hBottom = min(imgH, (box.bottom + faceH * 0.55f).toInt())
            val hW = hRight - hLeft
            val hH = hBottom - hTop
            if (hW <= 4 || hH <= 4) continue

            // Build face-exclusion polygon bitmap to protect 100% of interior facial skin/eyes/lips
            val faceMaskBmp = Bitmap.createBitmap(hW, hH, Bitmap.Config.ARGB_8888)
            val maskCanvas = Canvas(faceMaskBmp).apply {
                translate(-hLeft.toFloat(), -hTop.toFloat())
            }
            val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                style = Paint.Style.FILL
            }
            val facePts = face.getContour(FaceContour.FACE)?.points
            if (!facePts.isNullOrEmpty() && facePts.size >= 4) {
                val path = Path().apply {
                    moveTo(facePts[0].x, facePts[0].y)
                    for (i in 1 until facePts.size) lineTo(facePts[i].x, facePts[i].y)
                    close()
                }
                maskCanvas.drawPath(path, maskPaint)
            } else {
                maskCanvas.drawOval(
                    box.left.toFloat(),
                    box.top.toFloat(),
                    box.right.toFloat(),
                    box.bottom.toFloat(),
                    maskPaint
                )
            }

            val roiPx = IntArray(hW * hH)
            out.getPixels(roiPx, 0, hW, hLeft, hTop, hW, hH)
            val faceMaskPx = IntArray(hW * hH)
            faceMaskBmp.getPixels(faceMaskPx, 0, hW, 0, 0, hW, hH)
            faceMaskBmp.recycle()

            val roiCx = hW * 0.5f
            val roiCy = hH * 0.48f
            val invRx = 1f / (hW * 0.52f).coerceAtLeast(1f)
            val invRy = 1f / (hH * 0.54f).coerceAtLeast(1f)

            for (y in 0 until hH) {
                val rowOff = y * hW
                val imgY = hTop + y
                val ny = (y - roiCy) * invRy
                val ny2 = ny * ny
                for (x in 0 until hW) {
                    val idx = rowOff + x
                    // Skip interior face area
                    if ((faceMaskPx[idx] ushr 24) > 20) continue

                    val imgX = hLeft + x
                    val m = safeMaskWeight(personMask, imgW, imgH, imgX, imgY)
                    if (m <= 0.35f) continue

                    val c = roiPx[idx]
                    val r255 = Color.red(c).toFloat()
                    val g255 = Color.green(c).toFloat()
                    val b255 = Color.blue(c).toFloat()

                    val lum = 0.299f * r255 + 0.587f * g255 + 0.114f * b255
                    if (lum < 14f || lum > 215f) continue
                    if (isSkinTone(r255, g255, b255)) continue

                    // Soft ROI boundary feathering
                    val nx = (x - roiCx) * invRx
                    val distSq = nx * nx + ny2
                    if (distSq >= 1.15f) continue
                    val roiFeather = ((1.15f - distSq) / 0.35f).coerceIn(0f, 1f)
                    val maskFactor = ((m - 0.35f) / 0.45f).coerceIn(0f, 1f)
                    val w = intensity * 0.78f * roiFeather * maskFactor
                    if (w <= 0.01f) continue

                    val dR = r255 / 255f
                    val dG = g255 / 255f
                    val dB = b255 / 255f
                    val lumNorm = lum / 255f

                    // Luminance-preserving tint mixed with soft-light to retain silky strand highlights
                    val lumScale = (lumNorm / tLum).coerceIn(0.28f, 1.85f)
                    val tintR = (tR * lumScale).coerceIn(0f, 1f)
                    val tintG = (tG * lumScale).coerceIn(0f, 1f)
                    val tintB = (tB * lumScale).coerceIn(0f, 1f)

                    val slR = softLightChannel(dR, tR)
                    val slG = softLightChannel(dG, tG)
                    val slB = softLightChannel(dB, tB)

                    val targetR = tintR * 0.65f + slR * 0.35f
                    val targetG = tintG * 0.65f + slG * 0.35f
                    val targetB = tintB * 0.65f + slB * 0.35f

                    val outR = ((dR * (1f - w) + targetR * w) * 255f).roundToInt().coerceIn(0, 255)
                    val outG = ((dG * (1f - w) + targetG * w) * 255f).roundToInt().coerceIn(0, 255)
                    val outB = ((dB * (1f - w) + targetB * w) * 255f).roundToInt().coerceIn(0, 255)
                    roiPx[idx] = Color.argb(Color.alpha(c), outR, outG, outB)
                }
            }

            out.setPixels(roiPx, 0, hW, hLeft, hTop, hW, hH)
        }
    }

    // ==================== 3-LAYER ROI BLENDING ====================

    private fun blendRoiLayers(
        out: Bitmap,
        roiLeft: Int,
        roiTop: Int,
        roiW: Int,
        roiH: Int,
        softLightBmp: Bitmap,
        multiplyBmp: Bitmap,
        screenBmp: Bitmap
    ) {
        val count = roiW * roiH
        val dstPx = IntArray(count)
        val slPx = IntArray(count)
        val mulPx = IntArray(count)
        val scrPx = IntArray(count)

        out.getPixels(dstPx, 0, roiW, roiLeft, roiTop, roiW, roiH)
        softLightBmp.getPixels(slPx, 0, roiW, 0, 0, roiW, roiH)
        multiplyBmp.getPixels(mulPx, 0, roiW, 0, 0, roiW, roiH)
        screenBmp.getPixels(scrPx, 0, roiW, 0, 0, roiW, roiH)

        for (i in 0 until count) {
            val sl = slPx[i]
            val mul = mulPx[i]
            val scr = scrPx[i]
            if ((sl ushr 24) == 0 && (mul ushr 24) == 0 && (scr ushr 24) == 0) continue

            val dst = dstPx[i]
            var dR = Color.red(dst) / 255f
            var dG = Color.green(dst) / 255f
            var dB = Color.blue(dst) / 255f

            // 1. Soft-Light / Color-Preserving layer
            val slA = (sl ushr 24) / 255f
            if (slA > 0f) {
                val sR = Color.red(sl) / 255f
                val sG = Color.green(sl) / 255f
                val sB = Color.blue(sl) / 255f

                val softR = softLightChannel(dR, sR)
                val softG = softLightChannel(dG, sG)
                val softB = softLightChannel(dB, sB)

                val tintR = dR * (0.45f + 0.55f * sR) + sR * 0.12f
                val tintG = dG * (0.45f + 0.55f * sG) + sG * 0.12f
                val tintB = dB * (0.45f + 0.55f * sB) + sB * 0.12f

                val resR = (softR * 0.72f + tintR * 0.28f).coerceIn(0f, 1f)
                val resG = (softG * 0.72f + tintG * 0.28f).coerceIn(0f, 1f)
                val resB = (softB * 0.72f + tintB * 0.28f).coerceIn(0f, 1f)

                dR = dR * (1f - slA) + resR * slA
                dG = dG * (1f - slA) + resG * slA
                dB = dB * (1f - slA) + resB * slA
            }

            // 2. Multiply / Soft-Shadow layer
            val mulA = (mul ushr 24) / 255f
            if (mulA > 0f) {
                val mR = Color.red(mul) / 255f
                val mG = Color.green(mul) / 255f
                val mB = Color.blue(mul) / 255f

                val prodR = dR * mR
                val prodG = dG * mG
                val prodB = dB * mB

                dR = dR * (1f - mulA) + prodR * mulA
                dG = dG * (1f - mulA) + prodG * mulA
                dB = dB * (1f - mulA) + prodB * mulA
            }

            // 3. Screen / Specular Glow layer
            val scrA = (scr ushr 24) / 255f
            if (scrA > 0f) {
                val gR = Color.red(scr) / 255f
                val gG = Color.green(scr) / 255f
                val gB = Color.blue(scr) / 255f

                val screenR = 1f - (1f - dR) * (1f - gR)
                val screenG = 1f - (1f - dG) * (1f - gG)
                val screenB = 1f - (1f - dB) * (1f - gB)

                dR = dR * (1f - scrA) + screenR * scrA
                dG = dG * (1f - scrA) + screenG * scrA
                dB = dB * (1f - scrA) + screenB * scrA
            }

            dstPx[i] = Color.argb(
                Color.alpha(dst),
                (dR * 255f).roundToInt().coerceIn(0, 255),
                (dG * 255f).roundToInt().coerceIn(0, 255),
                (dB * 255f).roundToInt().coerceIn(0, 255)
            )
        }

        out.setPixels(dstPx, 0, roiW, roiLeft, roiTop, roiW, roiH)
    }

    // ==================== SMALL UTILITIES ====================

    private fun transparentOf(color: Int): Int = color and 0x00FFFFFF

    private fun softLightChannel(d: Float, s: Float): Float {
        return if (s <= 0.5f) {
            d - (1f - 2f * s) * d * (1f - d)
        } else {
            val g = if (d <= 0.25f) ((16f * d - 12f) * d + 4f) * d else sqrt(d)
            d + (2f * s - 1f) * (g - d)
        }
    }

    private fun buildClosedContourPath(top: List<PointF>, bottom: List<PointF>): Path {
        return Path().apply {
            moveTo(top[0].x, top[0].y)
            for (i in 1 until top.size) lineTo(top[i].x, top[i].y)
            for (p in bottom.reversed()) lineTo(p.x, p.y)
            close()
        }
    }

    private fun averagePoint(pts: List<PointF>): PointF {
        var sx = 0f
        var sy = 0f
        for (p in pts) {
            sx += p.x
            sy += p.y
        }
        return PointF(sx / pts.size, sy / pts.size)
    }

    private fun drawEllipticalGradient(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float,
        angleDeg: Float,
        colors: IntArray,
        stops: FloatArray
    ) {
        val safeRx = rx.coerceAtLeast(1f)
        val safeRy = ry.coerceAtLeast(1f)
        canvas.save()
        canvas.translate(cx, cy)
        if (angleDeg != 0f) canvas.rotate(angleDeg)
        canvas.scale(safeRx, safeRy)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(0f, 0f, 1f, colors, stops, Shader.TileMode.CLAMP)
        }
        canvas.drawCircle(0f, 0f, 1f, paint)
        canvas.restore()
    }

    private fun safeMaskWeight(
        personMask: FloatArray?,
        imgW: Int,
        imgH: Int,
        x: Int,
        y: Int
    ): Float {
        if (personMask == null || personMask.isEmpty()) return 1f
        val total = imgW * imgH
        if (personMask.size == total) {
            val idx = (y * imgW + x).coerceIn(0, personMask.lastIndex)
            return personMask[idx].coerceIn(0f, 1f)
        }
        val scale = sqrt(personMask.size.toDouble() / total.coerceAtLeast(1).toDouble())
        val mw = (imgW * scale).roundToInt().coerceAtLeast(1)
        val mh = (personMask.size / mw).coerceAtLeast(1)
        val mx = (x * mw / imgW.coerceAtLeast(1)).coerceIn(0, mw - 1)
        val my = (y * mh / imgH.coerceAtLeast(1)).coerceIn(0, mh - 1)
        val idx = (my * mw + mx).coerceIn(0, personMask.lastIndex)
        return personMask[idx].coerceIn(0f, 1f)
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
