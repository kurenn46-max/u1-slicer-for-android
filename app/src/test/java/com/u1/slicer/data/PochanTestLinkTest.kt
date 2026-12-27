package com.u1.slicer.data

import java.io.File
import java.net.URLEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PochanTestLinkTest {
    private val sha = "a".repeat(64)
    private fun link(
        url: String = "https://example.com/job.npjob",
        sha256: String = sha,
        mode: String = "slice_only",
        extra: String = ""
    ): String {
        val enc = URLEncoder.encode(url, "UTF-8")
        return "nightprint-pochan://slice?url=$enc&sha256=$sha256&name=Test%20Job&mode=$mode$extra"
    }

    @Test fun acceptsValidLink() {
        val r = PochanTestLink.parse(link())
        assertEquals("https://example.com/job.npjob", r.url)
        assertEquals(sha, r.sha256)
        assertEquals("Test Job", r.name)
        assertEquals("slice_only", r.mode)
        assertEquals("example.com", r.sourceHost)
    }

    @Test fun rejectsHttpUrl() {
        assertThrows(IllegalArgumentException::class.java) {
            PochanTestLink.parse(link(url = "http://example.com/job.npjob"))
        }
    }

    @Test fun rejectsCredentialUrl() {
        assertThrows(IllegalArgumentException::class.java) {
            PochanTestLink.parse(link(url = "https://user:pass@example.com/job.npjob"))
        }
    }

    @Test fun rejectsPrintMode() {
        assertThrows(IllegalArgumentException::class.java) {
            PochanTestLink.parse(link(mode = "print"))
        }
    }

    @Test fun rejectsMissingOrBadSha() {
        assertThrows(IllegalArgumentException::class.java) {
            PochanTestLink.parse(link(sha256 = "abc"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PochanTestLink.parse("nightprint-pochan://slice?url=https%3A%2F%2Fexample.com%2Fa.npjob")
        }
    }

    @Test fun rejectsUnknownAndDuplicateParams() {
        assertThrows(IllegalArgumentException::class.java) {
            PochanTestLink.parse(link(extra = "&run=gcode"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PochanTestLink.parse(link(extra = "&mode=slice_only"))
        }
    }

    @Test fun rejectsWrongSchemeAndHost() {
        assertThrows(IllegalArgumentException::class.java) {
            PochanTestLink.parse(link().replace("nightprint-pochan://", "https://"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PochanTestLink.parse(link().replace("://slice?", "://print?"))
        }
    }

    @Test fun parsesPastedLinkWithSurroundingText() {
        val pasted = "これ開いて " + link().replace("nightprint-pochan://", "pochan-purin://") + " よろしく"
        val r = PochanTestLink.parsePasted(pasted)
        assertEquals("https://example.com/job.npjob", r.url)
        assertEquals(sha, r.sha256)
    }

    @Test fun parsesBarePastedLink() {
        val r = PochanTestLink.parsePasted("  " + link() + "\n")
        assertEquals("Test Job", r.name)
    }

    @Test fun rejectsPastedTextWithoutLink() {
        assertThrows(IllegalArgumentException::class.java) {
            PochanTestLink.parsePasted("リンクなし")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PochanTestLink.parsePasted("   ")
        }
    }

    @Test fun pastedLinkKeepsSameValidation() {
        assertThrows(IllegalArgumentException::class.java) {
            PochanTestLink.parsePasted(link(mode = "print"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PochanTestLink.parsePasted(link(url = "http://example.com/job.npjob"))
        }
    }

    @Test fun verifiesPackageHash() {
        val file = File.createTempFile("pochan-test-", ".npjob").apply {
            writeBytes("hello".toByteArray()); deleteOnExit()
        }
        val helloSha = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"
        val ok = PochanTestLink.Request("https://example.com/a.npjob", helloSha, "t")
        PochanTestLink.verifyPackage(file, ok)
        val bad = ok.copy(sha256 = sha)
        assertThrows(IllegalArgumentException::class.java) {
            PochanTestLink.verifyPackage(file, bad)
        }
        assertTrue(PochanTestLink.sha256Hex(file) == helloSha)
    }
}
