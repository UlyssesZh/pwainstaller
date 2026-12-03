package io.github.ulysseszh.pwainstaller.browser

import android.app.Activity
import android.content.*
import android.graphics.BitmapFactory
import android.os.*
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.os.BundleCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import java.util.concurrent.Executors

/** A native PDF document above the browser; closing it preserves the loaded web page. */
class BrowserPdfActivity : Activity() {
	private lateinit var file: File
	private lateinit var name: String
	private lateinit var image: BrowserPdfPage
	private lateinit var progress: ProgressBar
	private lateinit var label: TextView
	private lateinit var previous: Button
	private lateinit var next: Button
	private val worker = Executors.newSingleThreadExecutor()
	private var remote: Messenger? = null
	private var bound = false
	private var page = 0
	private var count = 0
	private var sequence = 0
	private var requested: Pair<Int, Int>? = null
	private val receiver =
		Messenger(
			Handler(Looper.getMainLooper()) { message ->
				when (message.what) {
					BrowserPdfRenderer.OPEN -> {
						count = message.arg1
						if (count <= 0) {
							failed()
						} else {
							page = page.coerceIn(0, count - 1)
							render()
						}
					}

					BrowserPdfRenderer.PAGE -> {
						val descriptor = BundleCompat.getParcelable(message.data, "image", ParcelFileDescriptor::class.java)
						if (descriptor != null) {
							if (isDestroyed) {
								descriptor.close()
								return@Handler true
							}
							val version = message.data.getInt("sequence")
							worker.execute {
								val bitmap =
									runCatching {
										ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { BitmapFactory.decodeStream(it) }
									}.getOrNull()
								runOnUiThread {
									if (!isDestroyed && version == sequence) {
										if (bitmap == null) {
											failed()
										} else {
											image.show(bitmap)
											image.contentDescription = getString(R.string.pdf_page, page + 1, count)
											label.text = image.contentDescription
											progress.visibility = View.INVISIBLE
											previous.isEnabled = page > 0
											next.isEnabled = page + 1 < count
										}
									}
								}
							}
						}
					}

					BrowserPdfRenderer.ERROR -> {
						failed()
					}
				}
				true
			},
		)
	private val connection =
		object : ServiceConnection {
			override fun onServiceConnected(
				component: ComponentName,
				binder: IBinder,
			) {
				remote = Messenger(binder)
				try {
					ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
						send(BrowserPdfRenderer.OPEN, Bundle().apply { putParcelable("file", descriptor) })
					}
				} catch (_: Exception) {
					failed()
				}
			}

			override fun onServiceDisconnected(component: ComponentName) {
				remote = null
				failed()
			}
		}

	override fun onCreate(state: Bundle?) {
		super.onCreate(state)
		val directory = File(cacheDir, "browser-pdfs").canonicalFile
		file = File(directory, intent.getStringExtra("file").orEmpty()).canonicalFile
		if (file.parentFile != directory || !file.isFile) {
			finish()
			return
		}
		name = intent.getStringExtra("name") ?: "document.pdf"
		page = state?.getInt("page") ?: 0
		WindowCompat.setDecorFitsSystemWindows(window, false)
		val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
		ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
			val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
			view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
			insets
		}
		val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
		header.addView(button(getString(R.string.back), "‹") { finish() })
		header.addView(
			TextView(this).apply {
				text = name
				maxLines = 2
			},
			LinearLayout.LayoutParams(0, -2, 1f),
		)
		header.addView(button(getString(R.string.download), "↓") { save() })
		root.addView(header)
		progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
		root.addView(progress, LinearLayout.LayoutParams(-1, (3 * resources.displayMetrics.density).toInt()))
		image = BrowserPdfPage(this, ::render)
		image.setZoom(state?.getFloat("zoom") ?: 1f)
		root.addView(image, LinearLayout.LayoutParams(-1, 0, 1f))
		val footer = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
		previous = button(getString(R.string.pdf_previous), "‹") { changePage(-1) }
		next = button(getString(R.string.pdf_next), "›") { changePage(1) }
		previous.isEnabled = false
		next.isEnabled = false
		label =
			TextView(this).apply {
				text = getString(R.string.pdf_loading)
				gravity = Gravity.CENTER
			}
		footer.addView(previous)
		footer.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
		footer.addView(button(getString(R.string.pdf_zoom_out), "−") { image.setZoom(image.zoom / 1.5f) })
		footer.addView(button(getString(R.string.pdf_zoom_in), "+") { image.setZoom(image.zoom * 1.5f) })
		footer.addView(next)
		root.addView(footer)
		setContentView(root)
		bound = bindService(Intent(this, BrowserPdfRenderer::class.java), connection, BIND_AUTO_CREATE)
		if (!bound) {
			failed()
		}
	}

	private fun button(
		description: String,
		caption: String,
		action: () -> Unit,
	): Button =
		Button(this).apply {
			text = caption
			contentDescription = description
			minWidth = 0
			minimumWidth = (48 * resources.displayMetrics.density).toInt()
			setOnClickListener { action() }
		}

	private fun send(
		command: Int,
		values: Bundle = Bundle(),
	) {
		remote?.send(
			Message.obtain(null, command).apply {
				replyTo = receiver
				data = values
			},
		)
	}

	private fun render() {
		if (count == 0 || image.width == 0 || remote == null || isDestroyed) {
			return
		}
		val width = (image.width * image.zoom).toInt().coerceIn(64, 2048)
		if (requested == (page to width)) {
			return
		}
		requested = page to width
		sequence++
		progress.visibility = View.VISIBLE
		previous.isEnabled = false
		next.isEnabled = false
		try {
			send(
				BrowserPdfRenderer.PAGE,
				Bundle().apply {
					putInt("page", page)
					putInt("width", width)
					putInt("sequence", sequence)
				},
			)
		} catch (_: Exception) {
			failed()
		}
	}

	private fun changePage(delta: Int) {
		page = (page + delta).coerceIn(0, count - 1)
		image.reset()
		render()
	}

	private fun failed() {
		if (!isDestroyed && ::label.isInitialized) {
			requested = null
			progress.visibility = View.INVISIBLE
			label.setText(R.string.pdf_failed)
		}
	}

	private fun save() {
		startActivityForResult(
			Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
				addCategory(Intent.CATEGORY_OPENABLE)
				type = "application/pdf"
				putExtra(Intent.EXTRA_TITLE, name)
			},
			SAVE,
		)
	}

	override fun onActivityResult(
		request: Int,
		result: Int,
		data: Intent?,
	) {
		super.onActivityResult(request, result, data)
		val uri = data?.data
		if (request == SAVE && result == RESULT_OK && uri != null) {
			worker.execute {
				val success =
					runCatching {
						contentResolver.openOutputStream(uri)?.use { output -> file.inputStream().use { it.copyTo(output) } }
							?: error("Unable to open destination")
					}.isSuccess
				runOnUiThread {
					if (!isDestroyed) {
						Toast
							.makeText(
								this,
								if (success) {
									R.string.browser_page_saved
								} else {
									R.string.browser_download_failed
								},
								Toast.LENGTH_SHORT,
							).show()
					}
				}
			}
		}
	}

	override fun onSaveInstanceState(state: Bundle) {
		state.putInt("page", page)
		if (::image.isInitialized) {
			state.putFloat("zoom", image.zoom)
		}
		super.onSaveInstanceState(state)
	}

	override fun onDestroy() {
		runCatching { send(BrowserPdfRenderer.CLOSE) }
		if (bound) {
			unbindService(connection)
		}
		worker.shutdown()
		super.onDestroy()
	}

	private companion object {
		const val SAVE = 96
	}
}
