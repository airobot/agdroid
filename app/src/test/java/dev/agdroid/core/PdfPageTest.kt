package dev.agdroid.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PdfPageTest {
    @Test fun acceptsValidFiveByteSignatureAtOffsetZero() {
        assertTrue(PdfPage.isPdf("%PDF-".toByteArray()))
        assertTrue(PdfPage.isPdf("%PDF-1.7\n%...".toByteArray()))
        assertEquals(PdfPage.Check.Ok, PdfPage.check("%PDF-1.4\nbody".toByteArray()))
        PdfPage.requireValid("%PDF-1.4\nbody".toByteArray())
    }

    @Test fun rejectsShortFourByteOrOffsetSignature() {
        for (bad in listOf(
            ByteArray(0),
            "%PDF".toByteArray(),
            "%PDF 1.7".toByteArray(),
            " %PDF-1.7".toByteArray(),
            "\n%PDF-1.7".toByteArray(),
            "prefix %PDF-1.7".toByteArray(),
            "not a pdf".toByteArray(),
        )) {
            assertFalse("expected rejection for ${bad.decodeToString()}", PdfPage.isPdf(bad))
            assertEquals(PdfPage.Check.NotPdf, PdfPage.check(bad))
            try {
                PdfPage.requireValid(bad)
                fail()
            } catch (e: PdfPage.Invalid) {
                assertEquals(PdfPage.Check.NotPdf, e.reason)
            }
        }
    }

    @Test fun enforcesSixtyFourMiBCap() {
        assertEquals(64 * 1024 * 1024, PdfPage.MAX_BYTES)
        val atLimit = ByteArray(1024).also { "%PDF-".toByteArray().copyInto(it) }
        val overLimit = ByteArray(1025).also { "%PDF-".toByteArray().copyInto(it) }
        assertEquals(PdfPage.Check.Ok, PdfPage.check(atLimit, maxBytes = 1024))
        assertEquals(PdfPage.Check.TooLarge, PdfPage.check(overLimit, maxBytes = 1024))
        try {
            PdfPage.requireValid(overLimit, maxBytes = 1024)
            fail()
        } catch (e: PdfPage.Invalid) {
            assertEquals(PdfPage.Check.TooLarge, e.reason)
        }
    }

    @Test fun verticalTranslationBoundsKeepShortLandscapePageInViewAndAllowTallPagePan() {
        // 1x zoom never translates
        assertEquals(0f..0f, PdfPage.verticalTranslationBounds(1000f, 0f, 350f, 1f))
        // short landscape page (350px in 1000px viewport) at 2x = 700px <= 1000px: stays inside [0, 1000]
        val short2x = PdfPage.verticalTranslationBounds(1000f, 0f, 350f, 2f)
        assertEquals(500f, short2x.start, 0.01f)
        assertEquals(800f, short2x.endInclusive, 0.01f)
        // verify top >= 0 and bottom <= 1000 at both extremes
        for (ty in listOf(short2x.start, short2x.endInclusive)) {
            val top = (0f - 500f) * 2f + 500f + ty
            val bottom = (350f - 500f) * 2f + 500f + ty
            assertTrue("top $top >= 0", top >= -0.01f)
            assertTrue("bottom $bottom <= 1000", bottom <= 1000.01f)
        }
        // short landscape page at 4x = 1400px > 1000px: covers viewport with 400px pan range
        val short4x = PdfPage.verticalTranslationBounds(1000f, 0f, 350f, 4f)
        assertEquals(1100f, short4x.start, 0.01f)
        assertEquals(1500f, short4x.endInclusive, 0.01f)
        // full-height page at 2x: symmetric +-500px
        val full2x = PdfPage.verticalTranslationBounds(1000f, 0f, 1000f, 2f)
        assertEquals(-500f, full2x.start, 0.01f)
        assertEquals(500f, full2x.endInclusive, 0.01f)
    }
}
