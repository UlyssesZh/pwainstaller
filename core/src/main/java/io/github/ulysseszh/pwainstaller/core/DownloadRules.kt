package io.github.ulysseszh.pwainstaller.core

import java.net.URLDecoder

/** The download attribute is nullable: an empty attribute still requests a download. */
object DownloadRules {
	fun attachment(disposition: String?): Boolean =
		disposition
			.orEmpty()
			.substringBefore(';')
			.trim()
			.equals("attachment", true)

	fun displayPdf(
		mime: String?,
		disposition: String?,
		download: String?,
	): Boolean =
		mime
			.orEmpty()
			.substringBefore(';')
			.trim()
			.equals("application/pdf", true) && !attachment(disposition) && download == null

	fun filename(
		disposition: String?,
		download: String?,
		fallback: String,
	): String {
		val parameters =
			Regex(""";\s*([\w*]+)\s*=\s*(?:"((?:\\.|[^"\\])*)"|([^;]*))""")
				.findAll(disposition.orEmpty())
				.associate { match ->
					match.groupValues[1].lowercase() to
						if (match.groupValues[2].isNotEmpty()) {
							match.groupValues[2].replace(Regex("""\\(.)"""), "$1")
						} else {
							match.groupValues[3].trim()
						}
				}
		val extended =
			parameters["filename*"]?.let { value ->
				val parts = value.split('\'', limit = 3)
				if (parts.size == 3 && parts[0].equals("UTF-8", true)) {
					runCatching { URLDecoder.decode(parts[2].replace("+", "%2B"), "UTF-8") }.getOrNull()
				} else {
					null
				}
			}
		return sanitize(
			extended?.takeIf(String::isNotBlank) ?: parameters["filename"]?.takeIf(String::isNotBlank)
				?: download?.takeIf(String::isNotBlank) ?: fallback,
		)
	}

	fun sanitize(value: String): String =
		value
			.replace(Regex("[\\\\/\\p{Cntrl}\\u202a-\\u202e\\u2066-\\u2069]"), "_")
			.trim()
			.trim('.')
			.take(180)
			.ifBlank { "download" }
}
