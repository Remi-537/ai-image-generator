package com.kk.ai_image_generator_app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

internal class ZoomPhotoView(context: Context) : View(context) {
    private var photo: Bitmap? = null
    private var zoom = 1f
    private var offsetX = 0f
    private var offsetY = 0f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomTo((zoom * detector.scaleFactor).coerceIn(1f, 6f), detector.focusX, detector.focusY)
            return true
        }
    })

    private val gesture = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent) = true

        override fun onDoubleTap(event: MotionEvent): Boolean {
            zoomTo(if (zoom > 1f) 1f else 2.5f, event.x, event.y)
            return true
        }

        override fun onScroll(first: MotionEvent?, event: MotionEvent, dx: Float, dy: Float): Boolean {
            if (zoom > 1f && !pinch.isInProgress && event.pointerCount == 1) {
                offsetX -= dx
                offsetY -= dy
                constrain()
                invalidate()
            }
            return true
        }
    })

    fun show(bitmap: Bitmap) {
        photo = bitmap
        constrain()
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        gesture.onTouchEvent(event)
        return true
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        constrain()
    }

    override fun onDraw(canvas: Canvas) {
        val bitmap = photo ?: return
        val rect = fitPhoto(bitmap, width, height)
        val centerX = width / 2f + offsetX
        val centerY = height / 2f + offsetY
        val halfWidth = rect.width() * zoom / 2f
        val halfHeight = rect.height() * zoom / 2f
        rect.set(centerX - halfWidth, centerY - halfHeight, centerX + halfWidth, centerY + halfHeight)
        canvas.drawBitmap(bitmap, null, rect, paint)
    }

    private fun zoomTo(next: Float, focusX: Float, focusY: Float) {
        val factor = next / zoom
        val x = focusX - width / 2f
        val y = focusY - height / 2f
        offsetX = x + (offsetX - x) * factor
        offsetY = y + (offsetY - y) * factor
        zoom = next
        constrain()
        invalidate()
    }

    private fun constrain() {
        val bitmap = photo ?: return
        val rect = fitPhoto(bitmap, width, height)
        val maxX = ((rect.width() * zoom - width) / 2f).coerceAtLeast(0f)
        val maxY = ((rect.height() * zoom - height) / 2f).coerceAtLeast(0f)
        offsetX = offsetX.coerceIn(-maxX, maxX)
        offsetY = offsetY.coerceIn(-maxY, maxY)
    }
}

internal class WindowSelectionView(context: Context, private val photo: Bitmap) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var startX = 0f
    private var startY = 0f
    private var endX = 0f
    private var endY = 0f

    var region: Region? = null
        private set

    fun select(value: Region?) {
        region = value
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val bounds = fitPhoto(photo, width, height)
        paint.style = Paint.Style.FILL
        canvas.drawBitmap(photo, null, bounds, paint)
        val value = region ?: return
        val left = bounds.left + bounds.width() * value.left.toFloat()
        val top = bounds.top + bounds.height() * value.top.toFloat()
        val right = bounds.left + bounds.width() * value.right.toFloat()
        val bottom = bounds.top + bounds.height() * value.bottom.toFloat()
        paint.color = 0x443B6F50
        canvas.drawRect(left, top, right, bottom, paint)
        paint.color = Color.WHITE
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f * resources.displayMetrics.density
        canvas.drawRect(left, top, right, bottom, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val bounds = fitPhoto(photo, width, height)
        val x = ((event.x - bounds.left) / bounds.width()).coerceIn(0f, 1f)
        val y = ((event.y - bounds.top) / bounds.height()).coerceIn(0f, 1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!bounds.contains(event.x, event.y)) return false
                startX = x
                startY = y
                endX = x
                endY = y
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                endX = x
                endY = y
            }
            MotionEvent.ACTION_CANCEL -> return true
            else -> return true
        }
        region = Region(
            minOf(startX, endX).toDouble(), minOf(startY, endY).toDouble(),
            maxOf(startX, endX).toDouble(), maxOf(startY, endY).toDouble()
        )
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            if (kotlin.math.abs(endX - startX) < 0.02 || kotlin.math.abs(endY - startY) < 0.02) region = null
            performClick()
        }
        invalidate()
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}

private fun fitPhoto(bitmap: Bitmap, width: Int, height: Int): RectF {
    val scale = minOf(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
    val photoWidth = bitmap.width * scale
    val photoHeight = bitmap.height * scale
    return RectF((width - photoWidth) / 2f, (height - photoHeight) / 2f,
        (width + photoWidth) / 2f, (height + photoHeight) / 2f)
}
