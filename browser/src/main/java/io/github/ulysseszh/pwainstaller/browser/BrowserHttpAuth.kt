package io.github.ulysseszh.pwainstaller.browser

import android.os.Build
import android.webkit.WebView
import android.webkit.WebViewDatabase

/** WebViewDatabase gained credential access in API 26; WebView supplies it on API 24–25. */
internal object BrowserHttpAuth {
	fun read(view: WebView, origin: String, realm: String): Array<String>? =
		if (Build.VERSION.SDK_INT >= 26) {
			WebViewDatabase.getInstance(view.context).getHttpAuthUsernamePassword(origin, realm)
		} else {
			readLegacy(view, origin, realm)
		}

	fun save(view: WebView, origin: String, realm: String, username: String, password: String) {
		if (Build.VERSION.SDK_INT >= 26) {
			WebViewDatabase.getInstance(view.context).setHttpAuthUsernamePassword(origin, realm, username, password)
		} else {
			saveLegacy(view, origin, realm, username, password)
		}
	}

	@Suppress("DEPRECATION")
	private fun readLegacy(view: WebView, origin: String, realm: String): Array<String>? =
		view.getHttpAuthUsernamePassword(origin, realm)

	@Suppress("DEPRECATION")
	private fun saveLegacy(view: WebView, origin: String, realm: String, username: String, password: String) {
		view.setHttpAuthUsernamePassword(origin, realm, username, password)
	}
}
