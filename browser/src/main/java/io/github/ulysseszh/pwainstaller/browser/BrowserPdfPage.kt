package io.github.ulysseszh.pwainstaller.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View

/** One bounded raster at a time, with native panning and pinch/double-tap zoom. */
internal class BrowserPdfPage(
	context: Context,
	private val render: () -> Unit,
) : View(context) {
	private var bitmap: Bitmap? = null
	private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
	var zoom = 1f
		private set
	private var x = 0f
	private var y = 0f
	private val scale =
		ScaleGestureDetector(
			context,
			object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
				override fun onScale(detector: ScaleGestureDetector): Boolean {
					val previous = zoom
					zoom = (zoom * detector.scaleFactor).coerceIn(1f, 4f)
					val factor = zoom / previous
					x = detector.focusX + (x - detector.focusX) * factor
					y = detector.focusY + (y - detector.focusY) * factor
					constrain()
					invalidate()
					return true
				}

				override fun onScaleEnd(detector: ScaleGestureDetector) {
					render()
				}
			},
		)
	private val gestures =
		GestureDetector(
			context,
			object : GestureDetector.SimpleOnGestureListener() {
				override fun onDown(event: MotionEvent): Boolean = true

				override fun onScroll(
					first: MotionEvent?,
					last: MotionEvent,
					distanceX: Float,
					distanceY: Float,
				): Boolean {
					if (!scale.isInProgress) {
						x -= distanceX
						y -= distanceY
						constrain()
						invalidate()
					}
					return true
				}

				override fun onDoubleTap(event: MotionEvent): Boolean {
					setZoom(
						if (zoom > 1f) {
							1f
						} else {
							2f
						},
					)
					return true
				}
			},
		)

	init {
		setBackgroundColor(Color.DKGRAY)
		isFocusable = true
	}

	fun show(image: Bitmap) {
		// Let the render thread release the previous display list before GC frees
		// its bitmap; recycling it synchronously can invalidate a pending frame.
		bitmap = image
		constrain()
		invalidate()
	}

	fun reset() {
		zoom = 1f
		x = 0f
		y = 0f
	}

	fun setZoom(value: Float) {
		zoom = value.coerceIn(1f, 4f)
		constrain()
		invalidate()
		render()
	}

	private fun constrain() {
		val image = bitmap ?: return
		val factor = width.toFloat() / image.width * zoom
		x = x.coerceIn(minOf(0f, width - image.width * factor), 0f)
		y = y.coerceIn(minOf(0f, height - image.height * factor), 0f)
	}

	override fun onSizeChanged(
		w: Int,
		h: Int,
		oldw: Int,
		oldh: Int,
	) {
		constrain()
		post { render() }
	}

	override fun onDraw(canvas: Canvas) {
		super.onDraw(canvas)
		val image = bitmap ?: return
		val checkpoint = canvas.save()
		canvas.translate(x, y)
		val factor = width.toFloat() / image.width * zoom
		canvas.scale(factor, factor)
		canvas.drawBitmap(image, 0f, 0f, paint)
		canvas.restoreToCount(checkpoint)
	}

	override fun onTouchEvent(event: MotionEvent): Boolean {
		scale.onTouchEvent(event)
		gestures.onTouchEvent(event)
		if (event.actionMasked == MotionEvent.ACTION_UP) {
			performClick()
		}
		return true
	}

	override fun performClick(): Boolean {
		super.performClick()
		return true
	}
}
