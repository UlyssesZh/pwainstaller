package io.github.ulysseszh.pwainstaller

import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.ParcelFileDescriptor
import android.view.View
import android.webkit.CookieManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.github.ulysseszh.pwainstaller.browser.BrowserPdfActivity
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import io.github.ulysseszh.pwainstaller.browser.R as BrowserR

@RunWith(AndroidJUnit4::class)
class PdfBrowserTest {
	private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
	private val context get() = instrumentation.targetContext
	private lateinit var server: ServerSocket
	private val worker = Executors.newCachedThreadPool()
	private val requests = CopyOnWriteArrayList<Map<String, String>>()
	private lateinit var pdf: ByteArray
	private var browser: BrowserTestActivity? = null
	private val filename = "pwa-pdf-${UUID.randomUUID()}.pdf"

	@Before fun setup() {
		androidx.work.WorkManager
			.getInstance(context)
			.cancelAllWorkByTag(AdblockSettings.FETCH_TAG)
			.result
			.get(30, TimeUnit.SECONDS)
		val document = PdfDocument()
		try {
			repeat(2) { index ->
				val page = document.startPage(PdfDocument.PageInfo.Builder(300, 600, index + 1).create())
				page.canvas.drawColor(
					if (index == 0) {
						Color.RED
					} else {
						Color.BLUE
					},
				)
				page.canvas.drawText("Page ${index + 1}", 20f, 50f, Paint().apply { color = Color.WHITE })
				document.finishPage(page)
			}
			pdf = ByteArrayOutputStream().apply { document.writeTo(this) }.toByteArray()
		} finally {
			document.close()
		}
		server = ServerSocket(0)
		worker.execute {
			while (!server.isClosed) {
				val socket = runCatching { server.accept() }.getOrNull() ?: break
				worker.execute { runCatching { respond(socket) } }
			}
		}
	}

	@After fun cleanup() {
		instrumentation.runOnMainSync {
			val monitor = ActivityLifecycleMonitorRegistry.getInstance()
			Stage
				.values()
				.filter { it != Stage.DESTROYED }
				.flatMap { monitor.getActivitiesInStage(it) }
				.toSet()
				.forEach { it.finish() }
		}
		server.close()
		worker.shutdownNow()
	}

	private fun url(path: String) = "http://127.0.0.1:${server.localPort}$path"

	private fun respond(socket: Socket) {
		socket.use {
			val input = socket.getInputStream().bufferedReader()
			val path = input.readLine().split(' ')[1]
			val headers = mutableMapOf("path" to path)
			while (true) {
				val line = input.readLine()?.takeIf { it.isNotEmpty() } ?: break
				headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
			}
			requests.add(headers)
			var status = 200
			var extra = ""
			val body =
				when (path) {
					"/" -> {
						"""
						<!doctype html><meta name="viewport" content="width=device-width, initial-scale=1">
						<style>a,input { display:block; margin:20px; padding:8px; }</style>
						<input id="draft" value="Keep this draft">
						<a id="inline" href="/document">View PDF</a>
						<a id="download" href="/document" download="$filename">Download PDF</a>
						<a id="empty" href="/document" download>Download with URL name</a>
						<a id="attachment" href="/attachment">Attachment</a>
						<a id="redirect" href="/redirect" download="redirected.pdf">Redirected download</a>
						<a id="popup" href="/document" target="_blank" download="popup.pdf">Popup download</a>
						""".trimIndent().toByteArray()
					}

					"/redirect" -> {
						status = 302
						extra = "Location: /document\r\n"
						byteArrayOf()
					}

					else -> {
						if (path == "/attachment") {
							extra = "Content-Disposition: attachment; filename*=UTF-8''server%20name.pdf\r\n"
						}
						pdf
					}
				}
			val mime =
				if (path == "/") {
					"text/html"
				} else {
					"application/pdf"
				}
			socket.getOutputStream().use { output ->
				output.write("HTTP/1.1 $status OK\r\nContent-Type: $mime\r\n${extra}Content-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
				output.write(body)
			}
		}
	}

	private fun launch(): BrowserTestActivity {
		instrumentation.runOnMainSync { CookieManager.getInstance().setCookie(url("/"), "pdf_session=yes; Path=/") }
		val activity =
			instrumentation.startActivitySync(
				Intent(context, BrowserTestActivity::class.java)
					.putExtra("url", url("/"))
					.putExtra("agent", "PwaPdfTest/1.0")
					.putExtra("pdfHeader", "private")
					.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
			) as BrowserTestActivity
		browser = activity
		await("The fixture page and link observer must be ready") {
			evaluate("!!document.getElementById('inline') && !!window.__pwaDownloadLinks") == "true"
		}
		return activity
	}

	private fun evaluate(script: String): String {
		val latch = CountDownLatch(1)
		var value = ""
		instrumentation.runOnMainSync {
			browser!!.page.evaluateJavascript(script) {
				value = it
				latch.countDown()
			}
		}
		check(latch.await(5, TimeUnit.SECONDS)) { "JavaScript callback timed out" }
		return value
	}

	private fun tap(id: String) {
		val bounds =
			JSONObject(
				evaluate(
					"""
					(function () {
						var bounds = document.getElementById('$id').getBoundingClientRect();
						return { x: bounds.left + bounds.width / 2, y: bounds.top + bounds.height / 2, width: innerWidth };
					})()
					""".trimIndent(),
				),
			)
		val location = IntArray(2)
		var scale = 1.0
		instrumentation.runOnMainSync {
			browser!!.page.getLocationOnScreen(location)
			scale = browser!!.page.width / bounds.getDouble("width")
		}
		shell("input tap ${(location[0] + bounds.getDouble("x") * scale).toInt()} ${(location[1] + bounds.getDouble("y") * scale).toInt()}")
	}

	private fun shell(command: String): String =
		ParcelFileDescriptor
			.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
			.bufferedReader()
			.use { it.readText() }

	private fun resumed(): Activity? {
		var activity: Activity? = null
		instrumentation.runOnMainSync {
			activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()
		}
		return activity
	}

	private fun clickNative(description: String) {
		var clicked = false
		await("The native control must be available: $description") {
			instrumentation.runOnMainSync {
				fun visit(view: View) {
					if (view.contentDescription == description || (view is android.widget.TextView && view.text.toString() == description)) {
						clicked = view.performClick()
					} else if (view is android.view.ViewGroup) {
						repeat(view.childCount) { visit(view.getChildAt(it)) }
					}
				}
				val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).first()
				// Dialogs have their own root; accessibility also sees those windows.
				visit(activity.window.decorView)
			}
			if (!clicked) {
				val nodes =
					instrumentation.uiAutomation.rootInActiveWindow
						?.findAccessibilityNodeInfosByText(description)
						.orEmpty()
				clicked =
					nodes.any { node ->
						node.isClickable && node.isEnabled && node.text?.toString().equals(description, true) &&
							node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
					}
			}
			clicked
		}
		try {
			instrumentation.uiAutomation.waitForIdle(300, 3000)
		} catch (_: java.util.concurrent.TimeoutException) {
			// Progress notifications can keep producing accessibility events.
		}
	}

	private fun textVisible(text: String): Boolean =
		instrumentation.uiAutomation.rootInActiveWindow
			?.findAccessibilityNodeInfosByText(text)
			?.any { it.text?.toString() == text } == true

	private fun await(
		message: String,
		timeout: Long = 20000,
		predicate: () -> Boolean,
	) {
		val deadline = System.currentTimeMillis() + timeout
		while (System.currentTimeMillis() < deadline) {
			if (predicate()) {
				return
			}
			Thread.sleep(100)
		}
		fail("$message; requests=${requests.map { it["path"] }}")
	}

	@Test fun inlinePdfRendersPagesAndPreservesTheBrowser() {
		launch()
		tap("inline")
		await("PDF navigation must open the native viewer") { resumed() is BrowserPdfActivity }
		await("PdfRenderer must display the first page") { textVisible(context.getString(BrowserR.string.pdf_page, 1, 2)) }
		assertPageColor(Color.RED)
		clickNative(context.getString(BrowserR.string.pdf_next))
		await("The next PDF page must render") { textVisible(context.getString(BrowserR.string.pdf_page, 2, 2)) }
		assertPageColor(Color.BLUE)
		assertTrue(
			"PDF fetching must retain cookies, user agent and configured headers",
			requests.any {
				it["path"] == "/document" && it["cookie"].orEmpty().contains("pdf_session=yes") &&
					it["user-agent"] == "PwaPdfTest/1.0" && it["x-pdf"] == "private"
			},
		)
		clickNative(context.getString(BrowserR.string.back))
		await("Back must return to the original browser") { resumed() === browser }
		assertEquals("\"Keep this draft\"", evaluate("document.getElementById('draft').value"))
		// Scripted link activation must also retain the filename after returning.
		evaluate("document.getElementById('download').click()")
		await("The link's filename must appear in the download prompt") { textVisible(filename) }
		assertFalse(resumed() is BrowserPdfActivity)
	}

	private fun assertPageColor(expected: Int) {
		val bounds = android.graphics.Rect()
		val nodes =
			(1..2).flatMap { page ->
				instrumentation.uiAutomation.rootInActiveWindow
					?.findAccessibilityNodeInfosByText(context.getString(BrowserR.string.pdf_page, page, 2))
					.orEmpty()
			}
		nodes.forEach { node ->
			val candidate = android.graphics.Rect().also(node::getBoundsInScreen)
			if (candidate.height() > bounds.height()) {
				bounds.set(candidate)
			}
		}
		assertFalse("The rendered PDF page must be visible", bounds.isEmpty)
		await("The PDF's rendered color must reach the display") {
			val screenshot = instrumentation.uiAutomation.takeScreenshot()
			try {
				val pixel = screenshot.getPixel(bounds.centerX(), bounds.top + 30)
				kotlin.math.abs(Color.red(expected) - Color.red(pixel)) <= 8 && kotlin.math.abs(Color.blue(expected) - Color.blue(pixel)) <= 8
			} finally {
				screenshot.recycle()
			}
		}
	}

	@Test fun attachmentAndEmptyDownloadAttributesDoNotOpenTheViewer() {
		for ((link, name) in listOf("attachment" to "server name.pdf", "empty" to "document.pdf", "redirect" to "redirected.pdf", "popup" to "popup.pdf")) {
			launch()
			tap(link)
			await("$link must prompt for a download named $name") { textVisible(name) }
			assertFalse(resumed() is BrowserPdfActivity)
			clickNative(context.getString(android.R.string.cancel))
		}
	}

	@Test fun downloadedPdfUsesTheLinkFilename() {
		launch()
		if (Build.VERSION.SDK_INT <= 28) {
			shell("pm grant ${context.packageName} android.permission.WRITE_EXTERNAL_STORAGE")
		}
		tap("download")
		await("The download prompt must use the link filename") { textVisible(filename) }
		clickNative(context.getString(BrowserR.string.download))
		val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
		var id = -1L
		try {
			await("DownloadManager must finish saving the PDF with the link's filename") {
				manager.query(DownloadManager.Query()).use { cursor ->
					var complete = false
					while (cursor.moveToNext()) {
						if (cursor.getString(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE)) == filename) {
							id = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID))
							complete = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)) == DownloadManager.STATUS_SUCCESSFUL
						}
					}
					complete
				}
			}
			manager.openDownloadedFile(id).use { descriptor ->
				assertArrayEquals(pdf, ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() })
			}
		} finally {
			if (id >= 0) {
				manager.remove(id)
			}
		}
	}

	@Test fun generatedViewerSurvivesShrinkingAndKeepsTheApkSmall() {
		val packageName = "io.github.ulysseszh.pwainstaller.integrationpdf"
		val app =
			WebApp().apply {
				set("baseUrl", url("/"))
				set("packageName", packageName)
				set("adblockRules", "")
				manifest().put("name", "PDF fixture").put("start_url", url("/document")).put("scope", url("/"))
				validate()
			}
		val apk = ApkBuilder.build(context, app)
		val shared = File(context.getExternalFilesDir(null), "pdf-integration.apk")
		try {
			assertTrue("The minimal generated APK must remain below 400 KiB", apk.length() < 400 * 1024)
			apk.copyTo(shared, overwrite = true)
			shell("cp ${shared.absolutePath} /data/local/tmp/pdf-integration.apk")
			shell("chmod 644 /data/local/tmp/pdf-integration.apk")
			val installed = shell("pm install -r /data/local/tmp/pdf-integration.apk")
			assertTrue(installed, installed.contains("Success"))
			shell("am start -n $packageName/io.github.ulysseszh.pwainstaller.runtime.WebActivity")
			// The first WebView/provider process after a cold AVD boot can be slow.
			await("The generated app must retain its native PDF viewer after R8 shrinking", timeout = 60000) {
				textVisible(context.getString(BrowserR.string.pdf_page, 1, 2))
			}
			assertPageColor(Color.RED)
		} finally {
			shell("pm uninstall $packageName")
			shell("rm -f /data/local/tmp/pdf-integration.apk")
			shared.delete()
			apk.delete()
		}
	}
}
