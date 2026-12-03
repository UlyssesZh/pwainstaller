package io.github.ulysseszh.pwainstaller

/** Debug-only host for lifecycle and rendering regression checks in the app process. */
class BrowserTestActivity : io.github.ulysseszh.pwainstaller.browser.BrowserActivity() {
	val page get() = web
	val pageRoot get() = root

	override fun showBrowserBar() = false

	override fun initialUrl() = intent.getStringExtra("url")

	override fun userAgent() = intent.getStringExtra("agent")

	override fun requestHeaders(): Map<String, String> = intent.getStringExtra("pdfHeader")?.let { mapOf("X-PDF" to it) }.orEmpty()

	override fun webContentsDebuggingEnabled() = intent.getBooleanExtra("debug", false)

	fun back() = navigateBack()
}
