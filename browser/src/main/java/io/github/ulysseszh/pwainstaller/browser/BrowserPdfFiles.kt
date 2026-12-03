package io.github.ulysseszh.pwainstaller.browser

import android.content.Context
import android.webkit.CookieManager
import io.github.ulysseszh.pwainstaller.core.PackageNames
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.UUID

/** The PDF cache is private, seekable, bounded, and disposable. No parser runs here. */
internal object BrowserPdfFiles {
	const val LIMIT = 64L * 1024 * 1024

	fun create(context: Context): File {
		val directory = File(context.cacheDir, "browser-pdfs").apply { check(mkdirs() || isDirectory) }
		var total = 0L
		directory.listFiles().orEmpty().sortedByDescending(File::lastModified).forEach { file ->
			total += file.length()
			if (total > 2 * LIMIT || System.currentTimeMillis() - file.lastModified() > 86400000L) {
				file.delete()
			}
		}
		return File(directory, "${UUID.randomUUID()}.pdf")
	}

	fun fetch(
		file: File,
		source: String,
		page: String,
		agent: String,
		headerOrigin: String,
		headers: Map<String, String>,
		cancelled: () -> Boolean,
		progress: (Int) -> Unit,
	) {
		var url = PackageNames.webUrl(source)
		var authorization: String? = null
		val attempted = mutableSetOf<String>()
		try {
			repeat(10) {
				if (cancelled()) {
					throw InterruptedException()
				}
				val connection = URL(url).openConnection() as HttpURLConnection
				connection.instanceFollowRedirects = false
				connection.connectTimeout = 15000
				connection.readTimeout = 15000
				connection.setRequestProperty("User-Agent", agent)
				connection.setRequestProperty("Accept", "application/pdf")
				if (runCatching { PackageNames.sameOrigin(headerOrigin, url) }.getOrDefault(false)) {
					headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
				}
				if (runCatching { PackageNames.sameOrigin(page, url) }.getOrDefault(false)) {
					connection.setRequestProperty("Referer", page)
				}
				CookieManager.getInstance().getCookie(url)?.let { connection.setRequestProperty("Cookie", it) }
				authorization?.let { connection.setRequestProperty("Authorization", it) }
				try {
					val status = connection.responseCode
					connection.headerFields.filterKeys { it.equals("Set-Cookie", true) }.values.flatten().forEach {
						CookieManager.getInstance().setCookie(url, it)
					}
					if (status == 401) {
						val realm =
							Regex("(?i)\\bBasic\\s+realm=\"([^\"]*)\"")
								.find(connection.getHeaderField("WWW-Authenticate").orEmpty())
								?.groupValues
								?.get(1)
						val cached = realm?.let { BrowserCredentials.authorization(url, it) }
						if (cached != null && attempted.add(url)) {
							authorization = cached
							return@repeat
						}
					}
					if (status in listOf(301, 302, 303, 307, 308)) {
						val location = connection.getHeaderField("Location") ?: throw IOException("Redirect missing Location")
						val next = PackageNames.webUrl(URI(url).resolve(location).toString())
						require(!url.startsWith("https:") || !next.startsWith("http:")) { "Refusing HTTPS downgrade" }
						url = next
						authorization = null
					} else {
						require(status in 200..299) { "HTTP $status" }
						val size = connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
						require(size <= LIMIT) { "PDF exceeds 64 MiB" }
						var received = 0L
						var reported = -2
						connection.inputStream.use { input ->
							file.outputStream().use { output ->
								val buffer = ByteArray(32768)
								while (true) {
									if (cancelled()) {
										throw InterruptedException()
									}
									val count = input.read(buffer)
									if (count < 0) {
										break
									}
									received += count
									require(received <= LIMIT) { "PDF exceeds 64 MiB" }
									output.write(buffer, 0, count)
									val percent =
										if (size > 0) {
											(received * 100 / size).toInt().coerceIn(0, 100)
										} else {
											-1
										}
									if (reported != percent) {
										progress(percent)
										reported = percent
									}
								}
							}
						}
						require(received > 0) { "Empty PDF" }
						return
					}
				} finally {
					connection.disconnect()
				}
			}
			throw IOException("Too many redirects")
		} catch (error: Exception) {
			file.delete()
			throw error
		}
	}
}
