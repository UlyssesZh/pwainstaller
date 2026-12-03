package io.github.ulysseszh.pwainstaller.browser

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.app.DownloadManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.*
import android.webkit.*
import android.widget.ProgressBar
import android.widget.Toast
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.github.ulysseszh.pwainstaller.core.DownloadRules
import io.github.ulysseszh.pwainstaller.core.PackageNames
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal class BrowserDownloads(
	private val activity: Activity,
	private val headerOrigin: () -> String,
	private val headers: () -> Map<String, String>,
	private val pageFinished: (WebView) -> Unit,
	private val confirm: (String, () -> Unit) -> Unit,
	private val error: (Exception) -> Unit,
) {
	private data class Download(
		val url: String,
		val agent: String,
		val mime: String?,
		val name: String,
	)

	private val scripts = mutableMapOf<WebView, ScriptHandler?>()
	private val requests = ConcurrentHashMap<WebView, String>()
	private val worker = Executors.newSingleThreadExecutor()
	private val handler = Handler(Looper.getMainLooper())
	private var permission: Download? = null
	private var dialog: Dialog? = null
	private var cancelled: AtomicBoolean? = null
	private val script by lazy {
		activity.assets
			.open("downloads.js")
			.bufferedReader()
			.use { it.readText() }
	}

	fun attach(view: WebView) {
		scripts[view] =
			if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
				WebViewCompat.addDocumentStartJavaScript(view, script, setOf("*"))
			} else {
				null
			}
		view.setDownloadListener { url, agent, disposition, mime, _ ->
			pageFinished(view)
			link(view, url, agent) { link ->
				val page = link?.optString("page") ?: view.url.orEmpty()
				val attribute = link?.takeUnless { it.isNull("download") }?.optString("download")
				metadata(url, page, agent, disposition, mime) { target, responseDisposition, responseMime ->
					val sameOrigin = runCatching { PackageNames.sameOrigin(page, target) }.getOrDefault(false)
					val downloadName = attribute?.takeIf { sameOrigin || DownloadRules.attachment(responseDisposition) }
					val name = DownloadRules.filename(responseDisposition, downloadName, URLUtil.guessFileName(target, null, responseMime))
					if (DownloadRules.displayPdf(responseMime, responseDisposition, downloadName)) {
						openPdf(target, page, agent, name)
					} else {
						confirm(name) { download(Download(target, agent, responseMime, name)) }
					}
				}
			}
		}
	}

	fun inject(view: WebView) {
		if (scripts.containsKey(view) && scripts[view] == null) {
			view.evaluateJavascript(script, null)
		}
	}

	fun detach(view: WebView) {
		scripts.remove(view)?.remove()
		requests.remove(view)
		view.setDownloadListener(null)
	}

	fun request(
		view: WebView,
		request: WebResourceRequest,
	) {
		// WebView only reports the initial URL here, even for a redirect chain.
		if (request.isForMainFrame) {
			requests[view] = request.url.toString()
		}
	}

	private fun link(
		view: WebView,
		url: String,
		agent: String,
		result: (JSONObject?) -> Unit,
	) {
		val candidates = JSONArray(listOfNotNull(url, requests.remove(view)))
		val pages = scripts.keys.filter { it.isAttachedToWindow }.toMutableList()
		if (!pages.contains(view)) {
			pages.add(view)
		}
		var remaining = pages.size
		var latest: JSONObject? = null
		pages.forEach { page ->
			page.evaluateJavascript("window.__pwaDownloadLinks ? window.__pwaDownloadLinks($candidates) : null") { value ->
				val link = runCatching { JSONObject(value) }.getOrNull()
				if (link != null) {
					val previous = latest
					val unmatched = link.optBoolean("unmatched")
					if (previous == null || (!unmatched && previous.optBoolean("unmatched")) ||
						(unmatched == previous.optBoolean("unmatched") && link.optLong("time") > previous.optLong("time"))
					) {
						latest = link
					}
				}
				remaining--
				if (remaining == 0 && !activity.isFinishing && !activity.isDestroyed) {
					val candidate = latest
					if (candidate?.optBoolean("unmatched") == true) {
						val origin = headerOrigin()
						val requestHeaders = headers().toMap()
						worker.execute {
							val target =
								runCatching {
									BrowserRedirects.resolve(candidate.getString("url"), candidate.getString("page"), agent, origin, requestHeaders) {
										it.substringBefore('#') == url.substringBefore('#')
									}
								}.getOrNull()
							handler.post {
								if (!activity.isFinishing && !activity.isDestroyed) {
									result(candidate.takeIf { target?.substringBefore('#') == url.substringBefore('#') })
								}
							}
						}
					} else {
						result(candidate)
					}
				}
			}
		}
	}

	private fun download(download: Download) {
		if (Build.VERSION.SDK_INT <= 28 && activity.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
			permission = download
			activity.requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 74)
			return
		}
		try {
			val request =
				DownloadManager.Request(Uri.parse(download.url)).apply {
					CookieManager.getInstance().getCookie(download.url)?.let { addRequestHeader("Cookie", it) }
					addRequestHeader("User-Agent", download.agent)
					setMimeType(download.mime)
					setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
					setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, download.name)
				}
			(activity.getSystemService(Activity.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
			Toast.makeText(activity, R.string.download_started, Toast.LENGTH_SHORT).show()
		} catch (failure: Exception) {
			error(failure)
		}
	}

	fun permissionResult(results: IntArray) {
		val pending = permission
		permission = null
		if (pending != null && results.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
			download(pending)
		}
	}

	private fun metadata(
		url: String,
		page: String,
		agent: String,
		disposition: String?,
		mime: String?,
		result: (String, String?, String?) -> Unit,
	) {
		// Older providers start <a download> before making a request and supply
		// an unknown MIME type. Read the response headers without buffering its body.
		if (!mime.isNullOrBlank() && !mime.equals("application/octet-stream", true)) {
			result(url, disposition, mime)
			return
		}
		val cancel = AtomicBoolean()
		loading(cancel, R.string.download_loading, ProgressBar(activity))
		val origin = headerOrigin()
		val requestHeaders = headers().toMap()
		worker.execute {
			var response: BrowserRedirects.Response? = null
			runCatching {
				BrowserRedirects.resolve(url, page, agent, origin, requestHeaders, response = { response = it }, inside = { cancel.get() })
			}
			handler.post {
				if (!cancel.get() && !activity.isFinishing && !activity.isDestroyed) {
					dialog?.dismiss()
					result(response?.url ?: url, response?.disposition ?: disposition, response?.mime ?: mime)
				}
			}
		}
	}

	private fun loading(
		cancel: AtomicBoolean,
		title: Int,
		progress: ProgressBar,
	) {
		cancelled?.set(true)
		dialog?.dismiss()
		cancelled = cancel
		dialog =
			AlertDialog
				.Builder(activity)
				.setTitle(title)
				.setView(progress)
				.setNegativeButton(android.R.string.cancel) { _, _ -> cancel.set(true) }
				.setOnCancelListener { cancel.set(true) }
				.show()
	}

	private fun openPdf(
		url: String,
		page: String,
		agent: String,
		name: String,
	) {
		val cancel = AtomicBoolean()
		val progress = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
		loading(cancel, R.string.pdf_loading, progress)
		val origin = headerOrigin()
		val requestHeaders = headers().toMap()
		worker.execute {
			var file: java.io.File? = null
			try {
				val cached = BrowserPdfFiles.create(activity)
				file = cached
				BrowserPdfFiles.fetch(cached, url, page, agent, origin, requestHeaders, { cancel.get() }) { percent ->
					handler.post {
						if (!cancel.get()) {
							progress.isIndeterminate = percent < 0
							progress.progress = percent.coerceAtLeast(0)
						}
					}
				}
				handler.post {
					if (!cancel.get() && !activity.isFinishing && !activity.isDestroyed) {
						dialog?.dismiss()
						activity.startActivity(
							Intent(activity, BrowserPdfActivity::class.java)
								.putExtra("file", cached.name)
								.putExtra("name", name),
						)
					} else {
						cached.delete()
					}
				}
			} catch (failure: Exception) {
				file?.delete()
				handler.post {
					if (!cancel.get() && !activity.isDestroyed) {
						dialog?.dismiss()
						error(failure)
					}
				}
			}
		}
	}

	fun destroy() {
		cancelled?.set(true)
		dialog?.dismiss()
		dialog = null
		worker.shutdownNow()
		scripts.values.forEach { it?.remove() }
		scripts.clear()
		requests.clear()
	}
}
