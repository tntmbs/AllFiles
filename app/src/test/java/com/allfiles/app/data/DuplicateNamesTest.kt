package com.allfiles.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DuplicateNamesTest {
    @Test fun recognisesWhatsAppNames() {
        assertTrue(isMachineName("DOC-20241203-WA0012.pptx"))
        assertTrue(isMachineName("IMG-20250101-WA0003.jpg"))
        assertTrue(isMachineName("doc-20241203-wa0012"))
        assertFalse(isMachineName("מצגת שיעור.pptx"))
        assertFalse(isMachineName("DOC-report.pdf"))
    }

    @Test fun realNameBeatsWhatsAppName() {
        assertEquals("מצגת שיעור.pptx", betterName("DOC-20241203-WA0012.pptx", "מצגת שיעור.pptx"))
    }

    @Test fun keepsNewestRealName() {
        assertEquals("new.pdf", betterName("new.pdf", "old.pdf"))
        assertEquals("new.pdf", betterName("new.pdf", "DOC-20241203-WA0012.pdf"))
    }

    @Test fun bothMachineNamesKeepsNewest() {
        assertEquals("DOC-20241204-WA0001.pdf", betterName("DOC-20241204-WA0001.pdf", "DOC-20241203-WA0012.pdf"))
    }

    @Test fun blankOtherNameIsIgnored() {
        assertEquals("DOC-20241203-WA0012.pdf", betterName("DOC-20241203-WA0012.pdf", " "))
    }
}
