package com.meihoan.editor.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.util.Base64
import com.meihoan.editor.engine.BodyAdjustments
import com.meihoan.editor.engine.DetectedPerson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

/**
 * Gemini Cloud AI Image Editing client.
 * Supports:
 * - Proportion-driven realistic body reshaping (translates slider percentages into photorealistic
 *   clothing drape, lighting, natural anatomy, and straight background instructions).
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

    /**
     * Builds a realistic fashion-photography retouching prompt directly from slider percentages
     * and selected person(s).
     */
    fun buildBodyReshapePrompt(
        allPeople: List<DetectedPerson>,
        selectedPeople: List<DetectedPerson>,
        adj: BodyAdjustments
    ): String {
        val targetDesc = when {
            allPeople.size <= 1 -> "the main subject in this photo"
            selectedPeople.size == allPeople.size -> "all ${allPeople.size} people in this photo"
            else -> selectedPeople.joinToString(" and ") { it.positionDescription }
        }

        val edits = ArrayList<String>()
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
        if (adj.hips > 0.01f) {
            val pct = (adj.hips * 100).toInt()
            edits.add("naturally enhance the hip curve by about $pct% with realistic fabric stretch and natural shadows")
        }
        if (adj.arms > 0.01f) {
            val pct = (adj.arms * 100).toInt()
            edits.add("gently slim the upper arms by about $pct% while keeping skin tone and sleeves natural")
        }
        if (adj.legs > 0.01f) {
            val pct = (adj.legs * 100).toInt()
            edits.add("subtly elongate the legs by about $pct% while maintaining realistic ground perspective and footwear proportions")
        }

        val untouchedNote = if (allPeople.size > 1 && selectedPeople.size < allPeople.size) {
            " Do NOT modify any other people in the photo."
        } else ""

        return "Perform photorealistic fashion portrait retouching ONLY on $targetDesc: ${edits.joinToString("; ")}.$untouchedNote " +
            "Preserve the exact clothing design, fabric texture, pattern, lighting, face identity, hair, and keep every background line, wall, floor tile, and object 100% straight and undistorted."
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
