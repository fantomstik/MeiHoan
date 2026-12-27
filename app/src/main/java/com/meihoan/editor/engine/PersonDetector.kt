package com.meihoan.editor.engine

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.RectF
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.pose.Pose
import com.google.mlkit.vision.pose.PoseDetection
import com.google.mlkit.vision.pose.PoseLandmark
import com.google.mlkit.vision.pose.accurate.AccuratePoseDetectorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class DetectedPerson(
    val id: Int,
    val label: String,
    val face: Face?,
    val bodyRect: RectF,
    val leftShoulder: PointF,
    val rightShoulder: PointF,
    val leftElbow: PointF,
    val rightElbow: PointF,
    val leftHip: PointF,
    val rightHip: PointF,
    val leftKnee: PointF,
    val rightKnee: PointF,
    val leftAnkle: PointF,
    val rightAnkle: PointF,
    val positionDescription: String
) {
    val shoulderCenter: PointF
        get() = PointF((leftShoulder.x + rightShoulder.x) * 0.5f, (leftShoulder.y + rightShoulder.y) * 0.5f)

    val hipCenter: PointF
        get() = PointF((leftHip.x + rightHip.x) * 0.5f, (leftHip.y + rightHip.y) * 0.5f)

    val shoulderWidth: Float
        get() = max(40f, abs(rightShoulder.x - leftShoulder.x))

    val torsoHeight: Float
        get() = max(60f, abs(hipCenter.y - shoulderCenter.y))

    val chestCenter: PointF
        get() = PointF(
            shoulderCenter.x * 0.65f + hipCenter.x * 0.35f,
            shoulderCenter.y + torsoHeight * 0.32f
        )

    val waistCenter: PointF
        get() = PointF(
            shoulderCenter.x * 0.35f + hipCenter.x * 0.65f,
            shoulderCenter.y + torsoHeight * 0.72f
        )
}

/**
 * Automatic multi-person detector combining ML Kit Face Detection + Accurate Pose Detection.
 * Automatically locates shoulders, upper torso, waist, hips, upper arms, and legs for 1 or many people.
 */
object PersonDetector {

    private val faceDetector by lazy {
        val options = FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setContourMode(FaceDetectorOptions.CONTOUR_MODE_ALL)
            .build()
        FaceDetection.getClient(options)
    }

    private val poseDetector by lazy {
        val options = AccuratePoseDetectorOptions.Builder()
            .setDetectorMode(AccuratePoseDetectorOptions.SINGLE_IMAGE_MODE)
            .build()
        PoseDetection.getClient(options)
    }

    suspend fun detectAllPeople(bitmap: Bitmap): List<DetectedPerson> {
        val faces = detectFaces(bitmap).sortedBy { it.boundingBox.exactCenterX() }
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()

        // Case 1: Single person or no faces -> run full-frame accurate pose detection
        if (faces.size <= 1) {
            val face = faces.firstOrNull()
            val pose = detectPose(bitmap)
            if (face == null && pose == null) return emptyList()
            val person = buildPerson(
                id = 1,
                label = "Người 1",
                face = face,
                pose = pose,
                offsetX = 0f,
                offsetY = 0f,
                imgW = w,
                imgH = h,
                posDesc = "the main person in the photo"
            )
            return listOf(person)
        }

        // Case 2: Multiple people -> crop generous vertical slice per face and run Pose Detection on each
        val result = ArrayList<DetectedPerson>()
        faces.forEachIndexed { idx, face ->
            val fBox = face.boundingBox
            val fW = fBox.width().toFloat().coerceAtLeast(40f)
            val fH = fBox.height().toFloat().coerceAtLeast(40f)
            val fCx = fBox.exactCenterX()

            val cropLeft = (fCx - fW * 2.4f).toInt().coerceIn(0, bitmap.width - 2)
            val cropRight = (fCx + fW * 2.4f).toInt().coerceIn(cropLeft + 2, bitmap.width)
            val cropTop = (fBox.top - fH * 0.6f).toInt().coerceIn(0, bitmap.height - 2)
            val cropBottom = bitmap.height

            val cropW = (cropRight - cropLeft).coerceAtLeast(2)
            val cropH = (cropBottom - cropTop).coerceAtLeast(2)
            val cropBmp = Bitmap.createBitmap(bitmap, cropLeft, cropTop, cropW, cropH)
            val pose = detectPose(cropBmp)
            cropBmp.recycle()

            val posDesc = when {
                faces.size == 2 && idx == 0 -> "the person on the left (Person 1)"
                faces.size == 2 && idx == 1 -> "the person on the right (Person 2)"
                idx == 0 -> "the leftmost person (Person 1)"
                idx == faces.lastIndex -> "the rightmost person (Person ${idx + 1})"
                else -> "person #${idx + 1} from the left (near horizontal position ${((fCx / w) * 100).toInt()}%)"
            }

            result.add(
                buildPerson(
                    id = idx + 1,
                    label = "Người ${idx + 1}",
                    face = face,
                    pose = pose,
                    offsetX = cropLeft.toFloat(),
                    offsetY = cropTop.toFloat(),
                    imgW = w,
                    imgH = h,
                    posDesc = posDesc
                )
            )
        }
        return result
    }

    private fun buildPerson(
        id: Int,
        label: String,
        face: Face?,
        pose: Pose?,
        offsetX: Float,
        offsetY: Float,
        imgW: Float,
        imgH: Float,
        posDesc: String
    ): DetectedPerson {
        fun lm(type: Int): PointF? {
            val p = pose?.getPoseLandmark(type) ?: return null
            if (p.inFrameLikelihood < 0.35f) return null
            return PointF(
                (p.position.x + offsetX).coerceIn(0f, imgW - 1f),
                (p.position.y + offsetY).coerceIn(0f, imgH - 1f)
            )
        }

        // Fallback anatomical estimates from face if pose landmarks are partially occluded/cropped
        val fCx = face?.boundingBox?.exactCenterX() ?: (imgW * 0.5f)
        val fTop = face?.boundingBox?.top?.toFloat() ?: (imgH * 0.12f)
        val fBot = face?.boundingBox?.bottom?.toFloat() ?: (imgH * 0.28f)
        val fW = face?.boundingBox?.width()?.toFloat()?.coerceAtLeast(50f) ?: (imgW * 0.18f)
        val fH = face?.boundingBox?.height()?.toFloat()?.coerceAtLeast(50f) ?: (imgH * 0.16f)

        val lShoulder = lm(PoseLandmark.LEFT_SHOULDER)
            ?: PointF((fCx + fW * 0.85f).coerceIn(0f, imgW - 1f), (fBot + fH * 0.45f).coerceIn(0f, imgH - 1f))
        val rShoulder = lm(PoseLandmark.RIGHT_SHOULDER)
            ?: PointF((fCx - fW * 0.85f).coerceIn(0f, imgW - 1f), (fBot + fH * 0.45f).coerceIn(0f, imgH - 1f))

        // Ensure left/right are ordered nicely in image X (screenLeft vs screenRight)
        val screenLeftShoulder = if (rShoulder.x <= lShoulder.x) rShoulder else lShoulder
        val screenRightShoulder = if (rShoulder.x <= lShoulder.x) lShoulder else rShoulder
        val sWidth = max(fW * 1.4f, abs(screenRightShoulder.x - screenLeftShoulder.x))
        val sMidX = (screenLeftShoulder.x + screenRightShoulder.x) * 0.5f
        val sMidY = (screenLeftShoulder.y + screenRightShoulder.y) * 0.5f

        val lHipRaw = lm(PoseLandmark.LEFT_HIP)
        val rHipRaw = lm(PoseLandmark.RIGHT_HIP)
        val estTorsoH = sWidth * 1.42f
        val screenLeftHip = listOfNotNull(lHipRaw, rHipRaw).minByOrNull { it.x }
            ?: PointF((sMidX - sWidth * 0.36f).coerceIn(0f, imgW - 1f), (sMidY + estTorsoH).coerceIn(0f, imgH - 1f))
        val screenRightHip = listOfNotNull(lHipRaw, rHipRaw).maxByOrNull { it.x }
            ?: PointF((sMidX + sWidth * 0.36f).coerceIn(0f, imgW - 1f), (sMidY + estTorsoH).coerceIn(0f, imgH - 1f))

        val lElbowRaw = lm(PoseLandmark.LEFT_ELBOW)
        val rElbowRaw = lm(PoseLandmark.RIGHT_ELBOW)
        val screenLeftElbow = listOfNotNull(lElbowRaw, rElbowRaw).minByOrNull { it.x }
            ?: PointF((screenLeftShoulder.x - sWidth * 0.14f).coerceIn(0f, imgW - 1f), (screenLeftShoulder.y + estTorsoH * 0.55f).coerceIn(0f, imgH - 1f))
        val screenRightElbow = listOfNotNull(lElbowRaw, rElbowRaw).maxByOrNull { it.x }
            ?: PointF((screenRightShoulder.x + sWidth * 0.14f).coerceIn(0f, imgW - 1f), (screenRightShoulder.y + estTorsoH * 0.55f).coerceIn(0f, imgH - 1f))

        val hipMidY = (screenLeftHip.y + screenRightHip.y) * 0.5f
        val lKneeRaw = lm(PoseLandmark.LEFT_KNEE)
        val rKneeRaw = lm(PoseLandmark.RIGHT_KNEE)
        val screenLeftKnee = listOfNotNull(lKneeRaw, rKneeRaw).minByOrNull { it.x }
            ?: PointF(screenLeftHip.x, (hipMidY + estTorsoH * 0.85f).coerceIn(0f, imgH - 1f))
        val screenRightKnee = listOfNotNull(lKneeRaw, rKneeRaw).maxByOrNull { it.x }
            ?: PointF(screenRightHip.x, (hipMidY + estTorsoH * 0.85f).coerceIn(0f, imgH - 1f))

        val lAnkleRaw = lm(PoseLandmark.LEFT_ANKLE)
        val rAnkleRaw = lm(PoseLandmark.RIGHT_ANKLE)
        val screenLeftAnkle = listOfNotNull(lAnkleRaw, rAnkleRaw).minByOrNull { it.x }
            ?: PointF(screenLeftHip.x, min(imgH - 1f, hipMidY + estTorsoH * 1.65f))
        val screenRightAnkle = listOfNotNull(lAnkleRaw, rAnkleRaw).maxByOrNull { it.x }
            ?: PointF(screenRightHip.x, min(imgH - 1f, hipMidY + estTorsoH * 1.65f))

        val allPts = listOf(
            screenLeftShoulder, screenRightShoulder,
            screenLeftElbow, screenRightElbow,
            screenLeftHip, screenRightHip,
            screenLeftKnee, screenRightKnee,
            screenLeftAnkle, screenRightAnkle
        )
        val minX = max(0f, (allPts.minOf { it.x } - sWidth * 0.35f))
        val maxX = min(imgW - 1f, (allPts.maxOf { it.x } + sWidth * 0.35f))
        val minY = max(0f, min(fTop - fH * 0.25f, screenLeftShoulder.y - fH * 1.1f))
        val maxY = min(imgH - 1f, max(screenLeftAnkle.y, screenRightAnkle.y) + sWidth * 0.25f)

        return DetectedPerson(
            id = id,
            label = label,
            face = face,
            bodyRect = RectF(minX, minY, maxX, maxY),
            leftShoulder = screenLeftShoulder,
            rightShoulder = screenRightShoulder,
            leftElbow = screenLeftElbow,
            rightElbow = screenRightElbow,
            leftHip = screenLeftHip,
            rightHip = screenRightHip,
            leftKnee = screenLeftKnee,
            rightKnee = screenRightKnee,
            leftAnkle = screenLeftAnkle,
            rightAnkle = screenRightAnkle,
            positionDescription = posDesc
        )
    }

    private suspend fun detectFaces(bitmap: Bitmap): List<Face> = suspendCancellableCoroutine { cont ->
        try {
            val image = InputImage.fromBitmap(bitmap, 0)
            faceDetector.process(image)
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resume(emptyList()) }
        } catch (_: Exception) {
            cont.resume(emptyList())
        }
    }

    private suspend fun detectPose(bitmap: Bitmap): Pose? = suspendCancellableCoroutine { cont ->
        try {
            val image = InputImage.fromBitmap(bitmap, 0)
            poseDetector.process(image)
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resume(null) }
        } catch (_: Exception) {
            cont.resume(null)
        }
    }
}
