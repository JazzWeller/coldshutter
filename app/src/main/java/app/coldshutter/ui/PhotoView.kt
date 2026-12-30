package app.coldshutter.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.sqrt

/** Turns JPEG bytes into pixels and small copies, all in memory. */
object Pictures {
    private const val THUMB = 360

    /** Android refuses to draw anything much larger. The camera's normal photos are about 12.5 million pixels. */
    private const val MOST_PIXELS = 20_000_000

    /** Pixels in ordinary memory, so they can be blanked afterwards. The camera's rotation note is applied. */
    fun decode(jpeg: ByteArray, shortSide: Int? = null): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(jpeg))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
            val size = info.size
            val scale = if (shortSide != null) shortSide.toFloat() / minOf(size.width, size.height)
            else sqrt(MOST_PIXELS.toFloat() / (size.width.toFloat() * size.height))
            if (scale < 1) decoder.setTargetSize(maxOf(1, (size.width * scale).toInt()), maxOf(1, (size.height * scale).toInt()))
        }

    /** A square cut from the middle, as a small JPEG. */
    fun thumb(jpeg: ByteArray): ByteArray {
        val small = decode(jpeg, THUMB)
        val side = minOf(small.width, small.height)
        val square = Bitmap.createBitmap(small, (small.width - side) / 2, (small.height - side) / 2, side, side)
        val out = ByteArrayOutputStream()
        square.compress(Bitmap.CompressFormat.JPEG, 80, out)
        if (square !== small) square.blank()
        small.blank()
        return out.toByteArray()
    }
}

/** Overwrites the pixels, then frees them. */
fun Bitmap.blank() {
    if (isRecycled) return
    if (isMutable) eraseColor(0)
    recycle()
}

/** Shows one photo. Pinch or double-tap to zoom, drag to move. */
@SuppressLint("ViewConstructor")
class PhotoView(context: Context, private val photo: Bitmap) : View(context) {
    private val placement = Matrix()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var fit = 1f
    private var zoom = 1f
    private var x = 0f
    private var y = 0f

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomTo(zoom * detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }
    })
    private val drag = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            x -= distanceX
            y -= distanceY
            place()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            zoomTo(if (zoom > 1.5f) 1f else 3f, e.x, e.y)
            return true
        }
    })

    private fun zoomTo(wanted: Float, aroundX: Float, aroundY: Float) {
        val next = wanted.coerceIn(1f, 10f)
        // Keep the point under the fingers where it is.
        x = aroundX - (aroundX - x) * next / zoom
        y = aroundY - (aroundY - y) * next / zoom
        zoom = next
        place()
    }

    private fun place() {
        val w = photo.width * fit * zoom
        val h = photo.height * fit * zoom
        x = if (w <= width) (width - w) / 2 else x.coerceIn(width - w, 0f)
        y = if (h <= height) (height - h) / 2 else y.coerceIn(height - h, 0f)
        placement.setScale(fit * zoom, fit * zoom)
        placement.postTranslate(x, y)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        fit = minOf(w.toFloat() / photo.width, h.toFloat() / photo.height)
        place()
    }

    override fun onDraw(canvas: Canvas) {
        if (!photo.isRecycled) canvas.drawBitmap(photo, placement, paint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        pinch.onTouchEvent(event)
        if (!pinch.isInProgress) drag.onTouchEvent(event)
        return true
    }
}
