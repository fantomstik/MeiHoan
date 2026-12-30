package com.meihoan.editor.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.util.Base64
import com.meihoan.editor.engine.BlushStyle
import com.meihoan.editor.engine.BodyAdjustments
import com.meihoan.editor.engine.DecorStyle
import com.meihoan.editor.engine.DetectedPerson
import com.meihoan.editor.engine.LipFinish
import com.meihoan.editor.engine.MakeupConfig
import com.meihoan.editor.engine.MakeupEngine
import com.meihoan.editor.engine.MakeupStylePreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Gemini Cloud AI Image Editing client.
 * Supports:
 * - Proportion-driven realistic body reshaping across 11 anatomical regions.
 * - Full Makeup Studio & Hair Dye prompt translation preserving skin texture and facial identity.
 * - Multi-person targeting (edits only selected person(s) in group photos).
 * - Object removal with mask and custom prompts.
 * - Zero visible watermarks or AI badges.
 */
object GeminiImageClient {

    val SUPPORTED_MODELS = listOf(
        "gemini-nano-banana-2.1",
        "gemini-nano-banana-3",
        "gemini-3-pro-image",
        "gemini-3.1-flash-image",
        "gemini-2.5-flash-image"
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    sealed class AiResult {
        data class Success(val bitmap: Bitmap) : AiResult()
        data class Error(val message: String) : AiResult()
    }

    private fun colorToHex(color: Int): String {
        return String.format(Locale.US, "#%06X", color and 0xFFFFFF)
    }

    private fun buildTargetDesc(
        allPeople: List<DetectedPerson>,
        selectedPeople: List<DetectedPerson>
    ): Pair<String, String> {
        val targetDesc = when {
            allPeople.size <= 1 -> "the main subject in this photo"
            selectedPeople.size == allPeople.size -> "all ${allPeople.size} people in this photo"
            selectedPeople.isEmpty() -> "the main subject in this photo"
            else -> selectedPeople.joinToString(" and ") { it.positionDescription }
        }
        val untouchedNote = if (allPeople.size > 1 && selectedPeople.isNotEmpty() && selectedPeople.size < allPeople.size) {
            " Do NOT modify any other people in the photo."
        } else ""
        return targetDesc to untouchedNote
    }

    /**
     * Builds a realistic fashion-photography retouching prompt directly from all 11 slider percentages
     * and selected person(s).
     */
    fun buildBodyReshapePrompt(
        allPeople: List<DetectedPerson>,
        selectedPeople: List<DetectedPerson>,
        adj: BodyAdjustments
    ): String {
        val (targetDesc, untouchedNote) = buildTargetDesc(allPeople, selectedPeople)

        val edits = ArrayList<String>()
        if (adj.headSmall > 0.01f) {
            val pct = (adj.headSmall * 100).toInt()
            edits.add(
                "create a subtly balanced smaller head-to-body model ratio by about $pct% keeping facial identity, expression, and hairstyle completely intact"
            )
        }
        if (adj.swanNeck > 0.01f) {
            val pct = (adj.swanNeck * 100).toInt()
            edits.add(
                "refine a slender elongated swan neck by about $pct% with smooth natural collarbone and jawline transitions"
            )
        }
        if (adj.shoulders > 0.01f) {
            val pct = (adj.shoulders * 100).toInt()
            edits.add(
                "sculpt refined right-angle shoulders & slimmer trapezius line by about $pct% while keeping collars, straps, and sleeves crisp and natural"
            )
        }
        if (adj.chest > 0.01f) {
            val pct = (adj.chest * 100).toInt()
            edits.add(
                "enhance the upper torso/bust fullness proportionally by about $pct% with natural anatomical depth, realistic contour shading matching the outfit neckline, and authentic clothing drape, fabric tension, and folds (never looking artificially inflated or balloon-like)"
            )
        }
        if (adj.waist > 0.01f) {
            val pct = (adj.waist * 100).toInt()
            edits.add("naturally slim the waist by about $pct% while keeping clothing seams, belt/fabric creases, and posture realistic")
        }
        if (adj.tummy > 0.01f) {
            val pct = (adj.tummy * 100).toInt()
            edits.add(
                "create a flat natural lower abdomen by about $pct% smoothing outward belly fullness while keeping natural fabric folds and lighting"
            )
        }
        if (adj.hips > 0.01f) {
            val pct = (adj.hips * 100).toInt()
            edits.add("naturally enhance the hip curve by about $pct% with realistic fabric stretch and natural shadows")
        }
        if (adj.arms > 0.01f) {
            val pct = (adj.arms * 100).toInt()
            edits.add("gently slim the upper arms by about $pct% while keeping skin tone and sleeves natural")
        }
        if (adj.thighs > 0.01f) {
            val pct = (adj.thighs * 100).toInt()
            edits.add("naturally slim and tone the thighs by about $pct% keeping pants/skirt drape and skin shadows authentic")
        }
        if (adj.calves > 0.01f) {
            val pct = (adj.calves * 100).toInt()
            edits.add("gently slim the calves by about $pct% with natural muscle and ankle proportions")
        }
        if (adj.legs > 0.01f) {
            val pct = (adj.legs * 100).toInt()
            edits.add("subtly elongate the legs by about $pct% while maintaining realistic ground perspective and footwear proportions")
        }

        val editSummary = if (edits.isEmpty()) {
            "apply subtle natural fashion-model posture and proportion balance"
        } else {
            edits.joinToString("; ")
        }

        return "Perform photorealistic fashion portrait retouching ONLY on $targetDesc: $editSummary.$untouchedNote " +
            "Preserve the exact clothing design, fabric texture, pattern, lighting, face identity, hair, and keep every background line, wall, floor tile, and object 100% straight and undistorted."
    }

    /**
     * Builds a studio-grade Beauty Makeup & Hair Dye prompt from active MakeupConfig selections.
     */
    fun buildMakeupPrompt(
        allPeople: List<DetectedPerson>,
        selectedPeople: List<DetectedPerson>,
        config: MakeupConfig
    ): String {
        val (targetDesc, untouchedNote) = buildTargetDesc(allPeople, selectedPeople)
        val edits = ArrayList<String>()

        val stylePreset = MakeupStylePreset.entries.firstOrNull { it.id == config.styleId }
        if (stylePreset != null && stylePreset != MakeupStylePreset.NONE) {
            val pct = (config.styleIntensity * 100).toInt()
            edits.add("overall ${stylePreset.label} beauty aesthetic (around $pct% intensity)")
        }

        if (config.lipIntensity > 0.01f) {
            val pct = (config.lipIntensity * 100).toInt()
            val hex = colorToHex(config.lipColor)
            val finishDesc = when (config.lipFinish) {
                LipFinish.MATTE -> "soft velvety matte lipstick"
                LipFinish.GLOSS -> "plump glossy lipstick with natural specular shine"
                LipFinish.GRADIENT -> "Korean soft-blurred gradient inner-lip tint"
            }
            edits.add("apply $finishDesc in shade $hex at about $pct% opacity cleanly along the lip contours")
        }

        if (config.eyeshadowIntensity > 0.01f) {
            val pct = (config.eyeshadowIntensity * 100).toInt()
            val hex = colorToHex(config.eyeshadowColor)
            edits.add("blend soft eyeshadow in shade $hex ($pct% intensity) smoothly across the upper eyelids and outer corners")
        }

        if (config.eyelinerIntensity > 0.01f) {
            val pct = (config.eyelinerIntensity * 100).toInt()
            edits.add("draw crisp winged cat-eye eyeliner and curled wispy eyelashes ($pct% intensity) following the upper lash line")
        }

        if (config.aegyoSalIntensity > 0.01f) {
            val pct = (config.aegyoSalIntensity * 100).toInt()
            edits.add("add a subtle youthful aegyo-sal lower-eyelid highlight and gentle crease shadow ($pct% intensity)")
        }

        if (config.lensIntensity > 0.01f) {
            val pct = (config.lensIntensity * 100).toInt()
            if (config.lensCatchlightOnly) {
                edits.add("brighten the irises with crisp natural catchlights ($pct% intensity) while keeping the original eye color")
            } else {
                val hex = colorToHex(config.lensColor)
                edits.add("apply natural-looking colored contact lenses in tone $hex with bright realistic catchlights ($pct% intensity)")
            }
        }

        if (config.browIntensity > 0.01f) {
            val pct = (config.browIntensity * 100).toInt()
            val hex = colorToHex(config.browColor)
            edits.add("softly groom and define natural hair-stroke eyebrows in shade $hex ($pct% intensity)")
        }

        if (config.blushIntensity > 0.01f) {
            val pct = (config.blushIntensity * 100).toInt()
            val hex = colorToHex(config.blushStyle.color)
            val placement = if (config.blushStyle == BlushStyle.DOUYIN || config.blushStyle.highDrunk) {
                "high Douyin-style under-eye and nose-bridge flush"
            } else {
                "soft natural cheek blush"
            }
            edits.add("blend a $placement in shade $hex ($pct% intensity)")
        }

        if (config.contourIntensity > 0.01f) {
            val pct = (config.contourIntensity * 100).toInt()
            edits.add("apply subtle 3D nose-bridge and jawline shadow contouring ($pct% intensity) for refined facial depth")
        }

        if (config.highlightIntensity > 0.01f) {
            val pct = (config.highlightIntensity * 100).toInt()
            edits.add("add luminous 3D highlighter ($pct% intensity) on the cheekbones, nose bridge/tip, brow bone, and Cupid's bow")
        }

        if (config.decorIntensity > 0.01f) {
            val pct = (config.decorIntensity * 100).toInt()
            val decorDesc = when (config.decorStyle) {
                DecorStyle.FRECKLES -> "delicate natural sun-kissed freckles across the nose bridge and upper cheeks"
                DecorStyle.BEAUTY_MARK -> "a tiny refined beauty mark near the eye/cheekbone"
                DecorStyle.KIRA_BLING -> "fine sparkling Kira-Kira micro-glitter highlights around the eyelids"
            }
            edits.add("add $decorDesc ($pct% intensity)")
        }

        if (config.hairIntensity > 0.01f) {
            val pct = (config.hairIntensity * 100).toInt()
            val hex = colorToHex(config.hairColor)
            edits.add("dye the hair to a rich salon tone $hex ($pct% intensity) preserving individual hair strands, gloss, and natural shadows")
        }

        val editSummary = if (edits.isEmpty()) {
            "apply subtle natural editorial beauty makeup"
        } else {
            edits.joinToString("; ")
        }

        return "Perform high-end photorealistic beauty studio makeup retouching ONLY on $targetDesc: $editSummary.$untouchedNote " +
            "Strictly preserve the person's exact facial identity, bone structure, expression, authentic skin pores and texture, clothing, and keep every background line, wall, and object 100% straight, clean, and undistorted with NO logos or watermarks."
    }

    suspend fun editImage(
        apiKey: String,
        modelName: String,
        sourceBitmap: Bitmap,
        instruction: String,
        maskBitmap: Bitmap? = null
    ): AiResult = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext AiResult.Error("Chưa nhập Gemini API Key. Hãy bấm nút ⚙ ở góc trên để dán API Key.")
        }

        try {
            val parts = JSONArray()

            val origB64 = bitmapToBase64Jpeg(sourceBitmap, 92)
            parts.put(
                JSONObject().put(
                    "inline_data",
                    JSONObject()
                        .put("mime_type", "image/jpeg")
                        .put("data", origB64)
                )
            )

            if (maskBitmap != null) {
                val guide = sourceBitmap.copy(Bitmap.Config.ARGB_8888, true)
                val canvas = Canvas(guide)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = 190 }
                val scaledMask = if (maskBitmap.width == guide.width && maskBitmap.height == guide.height) {
                    maskBitmap
                } else {
                    Bitmap.createScaledBitmap(maskBitmap, guide.width, guide.height, true)
                }
                canvas.drawBitmap(scaledMask, 0f, 0f, paint)
                if (scaledMask != maskBitmap) scaledMask.recycle()

                val guideB64 = bitmapToBase64Jpeg(guide, 90)
                guide.recycle()

                parts.put(
                    JSONObject().put(
                        "inline_data",
                        JSONObject()
                            .put("mime_type", "image/jpeg")
                            .put("data", guideB64)
                    )
                )
            }

            val fullPrompt = buildString {
                append(instruction)
                append(" Output a clean, high-resolution photograph with NO watermarks, NO logos, NO badges, and NO text.")
            }
            parts.put(JSONObject().put("text", fullPrompt))

            val bodyJson = JSONObject()
                .put(
                    "contents",
                    JSONArray().put(
                        JSONObject()
                            .put("role", "user")
                            .put("parts", parts)
                    )
                )
                .put(
                    "generationConfig",
                    JSONObject().put(
                        "responseModalities",
                        JSONArray().put("TEXT").put("IMAGE")
                    )
                )

            val safeModel = modelName.trim().ifEmpty { SUPPORTED_MODELS.first() }
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$safeModel:generateContent?key=${apiKey.trim()}"
            val reqBody = bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            val request = Request.Builder().url(url).post(reqBody).build()

            client.newCall(request).execute().use { resp ->
                val respStr = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    val errMsg = try {
                        JSONObject(respStr).optJSONObject("error")?.optString("message")
                            ?: "HTTP ${resp.code}"
                    } catch (_: Exception) {
                        "HTTP ${resp.code}"
                    }
                    return@withContext AiResult.Error("Lỗi Gemini API: $errMsg")
                }

                val root = JSONObject(respStr)
                val candidates = root.optJSONArray("candidates")
                if (candidates == null || candidates.length() == 0) {
                    return@withContext AiResult.Error("AI không trả về ảnh. Hãy thử giảm % nhẹ hơn hoặc đổi model.")
                }

                val respParts = candidates.getJSONObject(0)
                    .optJSONObject("content")
                    ?.optJSONArray("parts")
                    ?: return@withContext AiResult.Error("Phản hồi AI không có dữ liệu ảnh.")

                var textReply = ""
                for (i in 0 until respParts.length()) {
                    val p = respParts.getJSONObject(i)
                    val inline = p.optJSONObject("inlineData") ?: p.optJSONObject("inline_data")
                    if (inline != null) {
                        val b64 = inline.optString("data", "")
                        if (b64.isNotEmpty()) {
                            val bytes = Base64.decode(b64, Base64.DEFAULT)
                            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                            if (bmp != null) {
                                return@withContext AiResult.Success(bmp.copy(Bitmap.Config.ARGB_8888, true))
                            }
                        }
                    }
                    if (p.has("text")) {
                        textReply += p.optString("text") + " "
                    }
                }

                AiResult.Error(
                    if (textReply.isNotBlank()) "AI trả lời chữ thay vì ảnh: ${textReply.trim()}"
                    else "Không tìm thấy ảnh trong kết quả AI."
                )
            }
        } catch (e: Exception) {
            AiResult.Error("Lỗi kết nối AI: ${e.localizedMessage ?: "Không rõ"}")
        }
    }

    private fun bitmapToBase64Jpeg(bitmap: Bitmap, quality: Int): String {
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
        return Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }
}
