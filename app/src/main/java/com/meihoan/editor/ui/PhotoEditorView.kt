package com.meihoan.editor.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.meihoan.editor.engine.DetectedPerson
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Interactive high-resolution photo editor canvas supporting:
 * - Auto-detected multi-person bounding boxes & tap-to-select person directly on photo
 * - Two-finger pinch-to-zoom (up to 6x) and pan
 * - Double-tap to reset zoom
 * - Before/After hold preview
 * - Manual Liquify Push, Red mask painting (Object Removal), and Blemish tap-to-heal
 */
class PhotoEditorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class TouchMode {
        VIEW_OR_SELECT_PERSON,
        PUSH_WARP,
        PINCH_SLIM,
        EXPAND_BLOAT,
        RESTORE_BRUSH,
        ERASE_MASK,
        BLEMISH_TAP
    }

    private var displayBitmap: Bitmap? = null
    private var compareBitmap: Bitmap? = null
    private var isShowingCompare = false

    private var detectedPeople: List<DetectedPerson> = emptyList()
    private var selectedPersonIds: Set<Int> = emptySet()
    var showPersonBoxes: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    private var maskBitmap: Bitmap? = null
    private var maskCanvas: Canvas? = null
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(175, 255, 65, 110)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val viewMatrix = Matrix()
    private val inverseMatrix = Matrix()
    private var currentScale = 1f
    private var minScale = 1f
    private val maxScale = 6f

    var touchMode: TouchMode = TouchMode.VIEW_OR_SELECT_PERSON
        set(value) {
            field = value
            invalidate()
        }

    var brushRadiusImg: Float = 90f

    var onPushStroke: ((startX: Float, startY: Float, endX: Float, endY: Float, radius: Float) -> Unit)? = null
    var onBrushDab: ((x: Float, y: Float, radius: Float, mode: TouchMode) -> Unit)? = null
    var onBlemishTap: ((x: Float, y: Float, radius: Float) -> Unit)? = null
    var onPersonTapped: ((personId: Int) -> Unit)? = null

    private var lastTouchImg = PointF()
    private var isStrokeActive = false
    private var isMultiTouch = false
    private var lastPanX = 0f
    private var lastPanY = 0f
    private val currentMaskPath = Path()
    private var previewCursorView: PointF? = null

    private val selectedBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF5A8A")
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
    }
    private val unselectedBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DDFF5A8A")
        style = Paint.Style.FILL
    }
    private val badgeUnselectedBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#AA171720")
        style = Paint.Style.FILL
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 28f
        isFakeBoldText = true
    }
    private val brushPreviewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 3f
    }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val factor = detector.scaleFactor
            val target = (currentScale * factor).coerceIn(minScale, maxScale)
            val applied = target / currentScale
            viewMatrix.postScale(applied, applied, detector.focusX, detector.focusY)
            currentScale = target
            invalidate()
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            fitToScreen()
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (touchMode == TouchMode.VIEW_OR_SELECT_PERSON && detectedPeople.isNotEmpty()) {
                val pt = viewToImage(e.x, e.y)
                val hit = detectedPeople.firstOrNull { it.bodyRect.contains(pt.x, pt.y) }
                if (hit != null) {
                    onPersonTapped?.invoke(hit.id)
                    return true
                }
            }
            return false
        }
    })

    fun setDetectedPeople(people: List<DetectedPerson>, selectedIds: Set<Int>) {
        detectedPeople = people
        selectedPersonIds = selectedIds
        invalidate()
    }

    fun setImage(bitmap: Bitmap?, resetZoom: Boolean = false) {
        displayBitmap = bitmap
        if (bitmap != null) {
            if (maskBitmap == null || maskBitmap?.width != bitmap.width || maskBitmap?.height != bitmap.height) {
                maskBitmap?.recycle()
                maskBitmap = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
                maskCanvas = Canvas(maskBitmap!!)
            }
            if (resetZoom) fitToScreen()
        }
        invalidate()
    }

    fun setCompareBitmap(bitmap: Bitmap?) {
        compareBitmap = bitmap
    }

    fun showCompare(show: Boolean) {
        isShowingCompare = show
        invalidate()
    }

    fun clearMask() {
        maskBitmap?.eraseColor(Color.TRANSPARENT)
        invalidate()
    }

    fun getMaskBitmap(): Bitmap? = maskBitmap

    fun hasMaskDrawn(): Boolean {
        val m = maskBitmap ?: return false
        val w = m.width
        val h = m.height
        val step = max(1, min(w, h) / 60)
        for (y in 0 until h step step) {
            for (x in 0 until w step step) {
                if (Color.alpha(m.getPixel(x, y)) > 20) return true
            }
        }
        return false
    }

    fun fitToScreen() {
        val bmp = displayBitmap ?: return
        if (width == 0 || height == 0) return
        val scaleX = width.toFloat() / bmp.width.toFloat()
        val scaleY = height.toFloat() / bmp.height.toFloat()
        minScale = min(scaleX, scaleY)
        currentScale = minScale

        val dx = (width - bmp.width * currentScale) * 0.5f
        val dy = (height - bmp.height * currentScale) * 0.5f

        viewMatrix.reset()
        viewMatrix.postScale(currentScale, currentScale)
        viewMatrix.postTranslate(dx, dy)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (displayBitmap != null) fitToScreen()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = if (isShowingCompare && compareBitmap != null) compareBitmap else displayBitmap
        if (bmp == null) return

        canvas.save()
        canvas.concat(viewMatrix)
        canvas.drawBitmap(bmp, 0f, 0f, null)

        if (!isShowingCompare && touchMode == TouchMode.ERASE_MASK && maskBitmap != null) {
            canvas.drawBitmap(maskBitmap!!, 0f, 0f, null)
        }
        canvas.restore()

        if (!isShowingCompare) {
            if (showPersonBoxes && touchMode == TouchMode.VIEW_OR_SELECT_PERSON) {
                drawPersonBoxes(canvas)
            }
            if (touchMode != TouchMode.VIEW_OR_SELECT_PERSON) {
                brushPreviewPaint.color = when (touchMode) {
                    TouchMode.PUSH_WARP, TouchMode.ERASE_MASK -> Color.argb(210, 0xFF, 0x5A, 0x8A)
                    TouchMode.PINCH_SLIM -> Color.argb(220, 0x36, 0xD6, 0xC3)
                    TouchMode.EXPAND_BLOAT -> Color.argb(220, 0xF6, 0xC8, 0x6E)
                    TouchMode.RESTORE_BRUSH -> Color.argb(220, 0xA8, 0xFF, 0xD8)
                    TouchMode.BLEMISH_TAP -> Color.argb(200, 255, 255, 255)
                    TouchMode.VIEW_OR_SELECT_PERSON -> Color.TRANSPARENT
                }
                previewCursorView?.let { c ->
                    canvas.drawCircle(c.x, c.y, brushRadiusImg * currentScale, brushPreviewPaint)
                }
            }
        }
    }

    private fun drawPersonBoxes(canvas: Canvas) {
        for (person in detectedPeople) {
            val isSel = selectedPersonIds.contains(person.id)
            val rect = RectF(person.bodyRect)
            viewMatrix.mapRect(rect)

            val boxPaint = if (isSel) selectedBoxPaint else unselectedBoxPaint
            canvas.drawRoundRect(rect, 18f, 18f, boxPaint)

            val label = if (isSel) "✓ ${person.label}" else person.label
            val tw = badgeTextPaint.measureText(label)
            val padH = 14f
            val badgeRect = RectF(rect.left, max(8f, rect.top - 42f), rect.left + tw + padH * 2, max(44f, rect.top - 4f))
            canvas.drawRoundRect(badgeRect, 14f, 14f, if (isSel) badgeBgPaint else badgeUnselectedBgPaint)
            canvas.drawText(label, badgeRect.left + padH, badgeRect.bottom - 10f, badgeTextPaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val bmp = displayBitmap ?: return false
        gestureDetector.onTouchEvent(event)
        scaleDetector.onTouchEvent(event)

        if (event.pointerCount >= 2) {
            isMultiTouch = true
            isStrokeActive = false
            previewCursorView = null
            val cx = (event.getX(0) + event.getX(1)) * 0.5f
            val cy = (event.getY(0) + event.getY(1)) * 0.5f
            if (event.actionMasked == MotionEvent.ACTION_MOVE && lastPanX != 0f) {
                viewMatrix.postTranslate(cx - lastPanX, cy - lastPanY)
                invalidate()
            }
            lastPanX = cx
            lastPanY = cy
            return true
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isMultiTouch = false
                lastPanX = 0f
                lastPanY = 0f
                val imgPt = viewToImage(event.x, event.y)
                lastTouchImg.set(imgPt)
                previewCursorView = PointF(event.x, event.y)

                when (touchMode) {
                    TouchMode.ERASE_MASK -> {
                        isStrokeActive = true
                        maskPaint.strokeWidth = brushRadiusImg * 2f
                        currentMaskPath.reset()
                        currentMaskPath.moveTo(imgPt.x, imgPt.y)
                        maskCanvas?.drawPoint(imgPt.x, imgPt.y, maskPaint)
                        invalidate()
                    }
                    TouchMode.PUSH_WARP -> {
                        isStrokeActive = true
                        invalidate()
                    }
                    TouchMode.PINCH_SLIM, TouchMode.EXPAND_BLOAT, TouchMode.RESTORE_BRUSH -> {
                        isStrokeActive = true
                        onBrushDab?.invoke(imgPt.x, imgPt.y, brushRadiusImg, touchMode)
                        invalidate()
                    }
                    TouchMode.BLEMISH_TAP -> {
                        onBlemishTap?.invoke(imgPt.x, imgPt.y, brushRadiusImg)
                    }
                    TouchMode.VIEW_OR_SELECT_PERSON -> {
                        lastPanX = event.x
                        lastPanY = event.y
                    }
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (isMultiTouch) return true
                val imgPt = viewToImage(event.x, event.y)
                previewCursorView = PointF(event.x, event.y)

                when (touchMode) {
                    TouchMode.ERASE_MASK -> {
                        if (isStrokeActive) {
                            currentMaskPath.lineTo(imgPt.x, imgPt.y)
                            maskCanvas?.drawPath(currentMaskPath, maskPaint)
                            invalidate()
                        }
                    }
                    TouchMode.PUSH_WARP -> {
                        if (isStrokeActive) {
                            val dist = hypot((imgPt.x - lastTouchImg.x).toDouble(), (imgPt.y - lastTouchImg.y).toDouble())
                            if (dist >= 6.0) {
                                onPushStroke?.invoke(lastTouchImg.x, lastTouchImg.y, imgPt.x, imgPt.y, brushRadiusImg)
                                lastTouchImg.set(imgPt)
                            }
                            invalidate()
                        }
                    }
                    TouchMode.PINCH_SLIM, TouchMode.EXPAND_BLOAT, TouchMode.RESTORE_BRUSH -> {
                        if (isStrokeActive) {
                            val dist = hypot((imgPt.x - lastTouchImg.x).toDouble(), (imgPt.y - lastTouchImg.y).toDouble())
                            val stepThreshold = max(5f, brushRadiusImg * 0.18f).toDouble()
                            if (dist >= stepThreshold) {
                                onBrushDab?.invoke(imgPt.x, imgPt.y, brushRadiusImg, touchMode)
                                lastTouchImg.set(imgPt)
                            }
                            invalidate()
                        }
                    }
                    TouchMode.VIEW_OR_SELECT_PERSON -> {
                        if (lastPanX != 0f) {
                            viewMatrix.postTranslate(event.x - lastPanX, event.y - lastPanY)
                            invalidate()
                        }
                        lastPanX = event.x
                        lastPanY = event.y
                    }
                    else -> invalidate()
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isStrokeActive = false
                isMultiTouch = false
                lastPanX = 0f
                lastPanY = 0f
                previewCursorView = null
                invalidate()
            }
        }
        return true
    }

    private fun viewToImage(vx: Float, vy: Float): PointF {
        viewMatrix.invert(inverseMatrix)
        val pts = floatArrayOf(vx, vy)
        inverseMatrix.mapPoints(pts)
        return PointF(pts[0], pts[1])
    }
}
