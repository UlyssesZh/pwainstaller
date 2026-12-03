package io.github.ulysseszh.pwainstaller.browser

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.*
import androidx.core.os.BundleCompat
import java.util.concurrent.Executors
import kotlin.math.sqrt

/** Untrusted PDF parsing runs without the application's permissions or filesystem access. */
class BrowserPdfRenderer : Service() {
	private val worker = Executors.newSingleThreadExecutor()
	private val documents = mutableMapOf<IBinder, PdfRenderer>()
	private val receiver =
		Messenger(
			Handler(Looper.getMainLooper()) { message ->
				val reply = message.replyTo ?: return@Handler true
				val command = message.what
				val data = message.data
				worker.execute {
					try {
						when (command) {
							OPEN -> {
								documents.remove(reply.binder)?.close()
								val descriptor =
									BundleCompat.getParcelable(data, "file", ParcelFileDescriptor::class.java)
										?: error("Missing PDF")
								val renderer =
									try {
										check(documents.size < 8) { "Too many open PDFs" }
										PdfRenderer(descriptor)
									} catch (error: Exception) {
										descriptor.close()
										throw error
									}
								documents[reply.binder] = renderer
								reply.send(Message.obtain(null, OPEN, renderer.pageCount, 0))
							}

							PAGE -> {
								render(reply, data)
							}

							CLOSE -> {
								documents.remove(reply.binder)?.close()
							}
						}
					} catch (_: Exception) {
						runCatching { reply.send(Message.obtain(null, ERROR)) }
					}
				}
				true
			},
		)

	override fun onBind(intent: Intent): IBinder = receiver.binder

	private fun render(
		reply: Messenger,
		data: Bundle,
	) {
		val renderer = documents[reply.binder] ?: error("PDF not open")
		renderer.openPage(data.getInt("page")).use { page ->
			val ratio = page.height.toDouble() / page.width.coerceAtLeast(1)
			require(ratio.isFinite() && ratio > 0) { "Invalid page size" }
			val width = minOf(data.getInt("width").coerceIn(64, 2048), sqrt(4_000_000 / ratio).toInt()).coerceAtLeast(1)
			val height = (width * ratio).toInt().coerceIn(1, 4_000_000 / width)
			val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
			try {
				bitmap.eraseColor(Color.WHITE)
				page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
				val pipe = ParcelFileDescriptor.createPipe()
				try {
					reply.send(
						Message.obtain(null, PAGE).apply {
							this.data =
								Bundle().apply {
									putParcelable("image", pipe[0])
									putInt("sequence", data.getInt("sequence"))
								}
						},
					)
					ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { output ->
						check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
					}
				} finally {
					pipe.forEach { runCatching { it.close() } }
				}
			} finally {
				bitmap.recycle()
			}
		}
	}

	override fun onDestroy() {
		worker.execute {
			documents.values.forEach { it.close() }
			documents.clear()
		}
		worker.shutdown()
		super.onDestroy()
	}

	internal companion object {
		const val OPEN = 1
		const val PAGE = 2
		const val CLOSE = 3
		const val ERROR = 4
	}
}
