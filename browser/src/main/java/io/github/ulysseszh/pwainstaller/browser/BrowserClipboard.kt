package io.github.ulysseszh.pwainstaller.browser

import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.WebView
import androidx.core.content.FileProvider
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/** Write-only, main-frame clipboard fallback. Every transfer requires native consent. */
internal class BrowserClipboard(
	private val activity: Activity,
	private val active: (WebView) -> Boolean,
	private val prompt: (String, () -> Unit, () -> Unit) -> Dialog,
) {
	private class Part(
		val type: String,
		val size: Int,
	) {
		val bytes = ByteArrayOutputStream()
	}

	private class Transfer(
		val view: WebView,
		val origin: Uri,
		val id: String,
		val reply: JavaScriptReplyProxy,
		val parts: List<Part>,
	) {
		var approved = false
		var committing = false
		var dialog: Dialog? = null
	}

	private val handler = Handler(Looper.getMainLooper())
	private val worker = Executors.newSingleThreadExecutor()
	private val scripts = mutableMapOf<WebView, ScriptHandler?>()
	private val script by lazy {
		activity.assets
			.open("clipboard.js")
			.bufferedReader()
			.use { it.readText() }
	}
	private var pending: Transfer? = null
	private val timeout = Runnable { cancel() }

	fun attach(view: WebView) {
		if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
			return
		}
		WebViewCompat.addWebMessageListener(view, "__pwaClipboardWrite", setOf("*")) { page, message, origin, main, reply ->
			if (message.type != WebMessageCompat.TYPE_STRING) {
				return@addWebMessageListener
			}
			val data = message.data ?: return@addWebMessageListener
			if (data.length > 70000) {
				return@addWebMessageListener
			}
			val request = runCatching { JSONObject(data) }.getOrNull() ?: return@addWebMessageListener
			val id = request.optString("id")
			if (!id.matches(Regex("[a-zA-Z0-9-]{1,64}"))) {
				return@addWebMessageListener
			}
			if (!main || !permitted(page, origin)) {
				reply(reply, id, "NotAllowedError")
				return@addWebMessageListener
			}
			try {
				if (request.getString("action") == "begin") {
					begin(page, origin, id, reply, request)
				} else {
					val transfer = pending
					check(transfer != null && transfer.view === page && transfer.origin == origin && transfer.id == id)
					check(transfer.approved && !transfer.committing)
					when (request.getString("action")) {
						"chunk" -> {
							val part = transfer.parts[request.getInt("part")]
							val bytes = Base64.decode(request.getString("data"), Base64.NO_WRAP)
							require(bytes.isNotEmpty() && bytes.size <= 49152 && part.bytes.size() + bytes.size <= part.size)
							part.bytes.write(bytes)
							reply(reply, id)
						}

						"commit" -> {
							require(transfer.parts.all { it.bytes.size() == it.size })
							commit(transfer)
						}

						else -> {
							error("Invalid clipboard operation")
						}
					}
				}
			} catch (_: Exception) {
				if (pending?.let { it.view === page && it.origin == origin && it.id == id } == true) {
					cancel("DataError")
				} else {
					reply(reply, id, "DataError")
				}
			}
		}
		scripts[view] =
			if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
				WebViewCompat.addDocumentStartJavaScript(view, script, setOf("*"))
			} else {
				null
			}
	}

	fun inject(view: WebView) {
		if (scripts.containsKey(view) && scripts[view] == null) {
			view.evaluateJavascript(script, null)
		}
	}

	private fun permitted(
		view: WebView,
		origin: Uri,
	): Boolean {
		val secure =
			origin.scheme == "https" ||
				(origin.scheme == "http" && origin.host in listOf("localhost", "127.0.0.1", "[::1]", "::1"))
		val url = view.url?.let(Uri::parse) ?: return false
		return secure && active(view) && view.isShown && !activity.isFinishing && !activity.isDestroyed &&
			origin.scheme == url.scheme && origin.host == url.host && port(origin) == port(url)
	}

	private fun port(uri: Uri): Int =
		uri.port.takeIf { it >= 0 } ?: if (uri.scheme == "https") {
			443
		} else {
			80
		}

	private fun begin(
		view: WebView,
		origin: Uri,
		id: String,
		reply: JavaScriptReplyProxy,
		request: JSONObject,
	) {
		if (pending != null || !activity.hasWindowFocus()) {
			reply(reply, id, "NotAllowedError")
			return
		}
		val entries = request.getJSONArray("parts")
		require(entries.length() in 1..2)
		val parts =
			(0 until entries.length()).map { index ->
				val entry = entries.getJSONObject(index)
				val type = entry.getString("type")
				val size = entry.getLong("size")
				require(type == "image/png" || type == "text/plain")
				require(size in 0..BrowserImages.LIMIT.toLong() && (type != "text/plain" || size <= 256 * 1024))
				Part(type, size.toInt())
			}
		require(parts.map { it.type }.distinct().size == parts.size && parts.sumOf { it.size.toLong() } <= BrowserImages.LIMIT)
		val transfer = Transfer(view, origin, id, reply, parts)
		pending = transfer
		handler.postDelayed(timeout, 120000)
		transfer.dialog =
			prompt(origin.toString(), {
				if (pending !== transfer) {
					return@prompt
				}
				if (permitted(view, origin)) {
					transfer.approved = true
					reply(reply, id)
				} else {
					cancel()
				}
			}, {
				if (pending === transfer) {
					cancel()
				}
			})
	}

	private fun commit(transfer: Transfer) {
		transfer.committing = true
		worker.execute {
			val clip = runCatching { clip(transfer.parts) }
			handler.post {
				if (pending !== transfer) {
					return@post
				}
				if (!permitted(transfer.view, transfer.origin)) {
					cancel()
					return@post
				}
				val result =
					clip.mapCatching {
						(activity.getSystemService(Activity.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(it)
					}
				finish(
					transfer,
					if (result.isSuccess) {
						null
					} else {
						"DataError"
					},
				)
			}
		}
	}

	private fun clip(parts: List<Part>): ClipData {
		val text = parts.find { it.type == "text/plain" }?.bytes?.toString("UTF-8")
		val image =
			parts.find { it.type == "image/png" }?.let { part ->
				val bytes = part.bytes.toByteArray()
				require(bytes.take(8) == listOf(137, 80, 78, 71, 13, 10, 26, 10).map(Int::toByte))
				val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
				BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
				require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight <= 16 * 1024 * 1024)
				val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
				val output =
					object : ByteArrayOutputStream() {
						override fun write(value: Int) {
							require(size() < BrowserImages.LIMIT)
							super.write(value)
						}

						override fun write(
							buffer: ByteArray,
							offset: Int,
							length: Int,
						) {
							require(size().toLong() + length <= BrowserImages.LIMIT)
							super.write(buffer, offset, length)
						}
					}
				try {
					check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
				} finally {
					bitmap.recycle()
				}
				val file = BrowserImages.store(activity.applicationContext, output.toByteArray(), "image/png").file
				FileProvider.getUriForFile(activity, "${activity.packageName}.images", file)
			}
		return ClipData(ClipDescription("", parts.map { it.type }.toTypedArray()), ClipData.Item(text, null, null, image))
	}

	private fun reply(
		proxy: JavaScriptReplyProxy,
		id: String,
		error: String? = null,
	) {
		runCatching { proxy.postMessage(JSONObject().put("id", id).put("error", error).toString()) }
	}

	private fun finish(
		transfer: Transfer,
		error: String?,
	) {
		pending = null
		handler.removeCallbacks(timeout)
		transfer.dialog?.dismiss()
		reply(transfer.reply, transfer.id, error)
	}

	fun cancel(error: String = "NotAllowedError") {
		pending?.let { finish(it, error) }
	}

	fun navigating(view: WebView) {
		if (pending?.view === view) {
			cancel()
		}
	}

	fun detach(view: WebView) {
		navigating(view)
		scripts.remove(view)?.remove()
		if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
			WebViewCompat.removeWebMessageListener(view, "__pwaClipboardWrite")
		}
	}

	fun destroy() {
		cancel()
		scripts.values.forEach { it?.remove() }
		scripts.clear()
		worker.shutdownNow()
	}
}
