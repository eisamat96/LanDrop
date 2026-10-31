package dev.emili.landrop.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PairingLinkTest {
    private val fp = "ab".repeat(32)

    @Test fun roundTrip() {
        val link = PairingLink(listOf("192.168.1.136", "10.0.0.2"), 47820, fp, "c0de", "My Desk & Co")
        assertEquals(link, PairingLink.parse(link.toUri()))
    }

    @Test fun rejectsBadInput() {
        assertNull(PairingLink.parse("https://example.com"))
        assertNull(PairingLink.parse("landrop://pair?h=1.2.3.4&p=1&fp=zz&c=x"))
        assertNull(PairingLink.parse("landrop://pair?h=&p=1&fp=$fp&c=x"))
        assertNull(PairingLink.parse("landrop://pair?h=1.2.3.4&p=99999&fp=$fp&c=x"))
    }

    @Test fun classifiesLinks() {
        assertEquals(Kind.LINK, classifyText(" https://example.com/a?b=c "))
        assertEquals(Kind.LINK, classifyText("www.example.com"))
        assertEquals(Kind.TEXT, classifyText("see https://example.com"))
        assertEquals("https://www.x.com", linkUrl("www.x.com"))
    }

    @Test fun sanitizesFileNames() {
        assertEquals("passwd", sanitizeFileName("../../etc/passwd"))
        assertEquals("bashrc", sanitizeFileName(".bashrc"))
        assertEquals("file", sanitizeFileName("..."))
        assertEquals("a b.pdf", sanitizeFileName("C:\\x\\a b.pdf"))
    }
}
