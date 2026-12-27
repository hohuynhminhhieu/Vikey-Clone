package app.vikey.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalLMTest {
    @Test fun learnsPhraseAndPredictsNextWords() {
        var t = 1000L
        val lm = PersonalLexicon { t += 500L; t }
        repeat(3) {
            lm.onWordBoundary("Bếp", "bep", true, "")
            lm.onWordBoundary("Nhà", "nha", true, "Bếp ")
            lm.onWordBoundary("Linh", "linh", true, "Bếp Nhà ")
            lm.flushPendingWord()
        }
        assertEquals(listOf("Nhà"), lm.nextWords("Bếp ", 3))
        assertEquals(listOf("Linh"), lm.nextWords("Bếp Nhà ", 3))
        val (w, p, _) = lm.stats()
        assertEquals(3, w)
        assertTrue(p >= 3) // 2 bigrams + 1 trigram
    }

    @Test fun learnsSelfCorrectionAndDoesNotLearnDiscardedTypo() {
        var t = 1000L
        val lm = PersonalLexicon { t += 500L; t }
        repeat(2) {
            lm.onWordBoundary("khog", "khog", true, "anh ")
            lm.onBackspaceDeletedWord("khog", "khog")
            lm.onWordBoundary("không", "khoong", true, "anh ")
            lm.flushPendingWord()
        }
        assertFalse(lm.isProtectedWord("khog", "khog"))
        val fix = lm.findCorrection("khog", "khog", "anh ")
        assertNotNull(fix)
        assertEquals("không", fix!!.first)
        assertTrue(fix.second)
    }

    @Test fun correctsTypoIntoLearnedPhrase() {
        var t = 1000L
        val lm = PersonalLexicon { t += 500L; t }
        repeat(3) {
            lm.onWordBoundary("Bếp", "bep", true, "")
            lm.onWordBoundary("Nhà", "nha", true, "Bếp ")
            lm.onWordBoundary("Linh", "linh", true, "Bếp Nhà ")
            lm.flushPendingWord()
        }
        val fix = lm.findCorrection("lih", "Lih", "Bếp Nhà ")
        assertNotNull(fix)
        assertEquals("Linh", fix!!.first)

        val accentFix = lm.findCorrection("nha", "nha", "Bếp ")
        assertNotNull(accentFix)
        assertEquals("Nhà", accentFix!!.first)
    }

    @Test fun explicitKeepProtectsWordAndBlocksFix() {
        var t = 1000L
        val lm = PersonalLexicon { t += 500L; t }
        repeat(2) {
            lm.onWordBoundary("ko", "ko", true, "em ")
            lm.onBackspaceDeletedWord("ko", "ko")
            lm.onWordBoundary("không", "khoong", true, "em ")
            lm.flushPendingWord()
        }
        assertNotNull(lm.findCorrection("ko", "ko", "em "))
        lm.recordExplicitKeep("ko", "ko", true, "em ")
        assertTrue(lm.isProtectedWord("ko", "ko"))
        assertNull(lm.findCorrection("ko", "ko", "em "))
    }

    @Test fun serializationRoundTripsCleanly() {
        var t = 1000L
        val lm = PersonalLexicon { t += 500L; t }
        repeat(3) {
            lm.onWordBoundary("OmniRoute", "omniroute", false, "")
            lm.onWordBoundary("Gateway", "gateway", false, "OmniRoute ")
            lm.flushPendingWord()
        }
        repeat(2) {
            lm.onWordBoundary("dc", "dc", true, "")
            lm.onBackspaceDeletedWord("dc", "dc")
            lm.onWordBoundary("được", "duoc", true, "")
            lm.flushPendingWord()
        }
        val data = lm.serialize()
        val restored = PersonalLexicon()
        restored.deserialize(data)
        assertEquals(listOf("Gateway"), restored.nextWords("OmniRoute ", 3))
        assertEquals("được", restored.findCorrection("dc", "dc", "")?.first)
        assertTrue(restored.isProtectedWord("OmniRoute", "omniroute"))
    }
}
