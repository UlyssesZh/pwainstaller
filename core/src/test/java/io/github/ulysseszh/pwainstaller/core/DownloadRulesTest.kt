package io.github.ulysseszh.pwainstaller.core

import org.junit.Assert.*
import org.junit.Test

class DownloadRulesTest {
	@Test fun pdfNavigationRespectsBothDownloadSignals() {
		assertTrue(DownloadRules.displayPdf("application/pdf", null, null))
		assertTrue(DownloadRules.displayPdf("Application/PDF; charset=binary", "inline; filename=report.pdf", null))
		assertFalse(DownloadRules.displayPdf("application/pdf", "Attachment; filename=report.pdf", null))
		assertFalse(DownloadRules.displayPdf("application/pdf", "inline", ""))
		assertFalse(DownloadRules.displayPdf("application/pdf", null, "local.pdf"))
		assertFalse(DownloadRules.displayPdf("application/octet-stream", null, null))
	}

	@Test fun filenamesPreferResponseThenLinkThenUrl() {
		assertEquals("server.pdf", DownloadRules.filename("attachment; filename=server.pdf", "link.pdf", "url.pdf"))
		assertEquals("link.pdf", DownloadRules.filename("inline", "link.pdf", "url.pdf"))
		assertEquals("url.pdf", DownloadRules.filename(null, "", "url.pdf"))
		assertEquals("a;b.pdf", DownloadRules.filename("inline; filename=\"a;b.pdf\"", null, "url.pdf"))
		assertEquals("a\"b.pdf", DownloadRules.filename("attachment; filename=\"a\\\"b.pdf\"", null, "url.pdf"))
	}

	@Test fun extendedNamesAndUntrustedPathsAreHandledSafely() {
		assertEquals("你好+1.pdf", DownloadRules.filename("attachment; filename=old.pdf; filename*=UTF-8''%E4%BD%A0%E5%A5%BD+1.pdf", null, "url.pdf"))
		assertEquals("old.pdf", DownloadRules.filename("attachment; filename=old.pdf; filename*=UTF-8''%zz", null, "url.pdf"))
		assertEquals("_.._report.pdf", DownloadRules.filename(null, "../..\\report.pdf", "url.pdf"))
		assertEquals("download", DownloadRules.filename(null, "..", "url.pdf"))
		assertEquals("report_.pdf", DownloadRules.filename(null, "report\n.pdf", "url.pdf"))
	}
}
