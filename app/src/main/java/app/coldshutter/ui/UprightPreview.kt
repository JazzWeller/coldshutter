package app.coldshutter.ui

import android.annotation.SuppressLint
import android.content.Context
import android.util.Size
import android.view.SurfaceView
import android.view.ViewGroup

/**
 * Shows the camera as large as fits without stretching. [preview] is how the sensor sees it, wider than tall, so
 * on an upright phone it is turned on its side. Tablets and unfolded phones may be held either way, so [sensorTurn], the
 * angle between the sensor and the device, is compared with how the screen is turned right now.
 */
@SuppressLint("ViewConstructor")
class UprightPreview(context: Context, private val surface: SurfaceView, private val preview: Size, private val sensorTurn: Int) : ViewGroup(context) {
    init { addView(surface) }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val width = MeasureSpec.getSize(widthSpec)
        val height = MeasureSpec.getSize(heightSpec)
        val screenTurn = (display?.rotation ?: 0) * 90
        val onItsSide = (sensorTurn - screenTurn) % 180 != 0
        val wide = if (onItsSide) preview.height else preview.width
        val tall = if (onItsSide) preview.width else preview.height
        val across = minOf(width, height * wide / tall)
        val down = across * tall / wide
        surface.measure(MeasureSpec.makeMeasureSpec(across, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(down, MeasureSpec.EXACTLY))
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val x = (right - left - surface.measuredWidth) / 2
        val y = (bottom - top - surface.measuredHeight) / 2
        surface.layout(x, y, x + surface.measuredWidth, y + surface.measuredHeight)
    }
}
