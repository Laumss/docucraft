package me.laumss.docucraft

import me.laumss.docucraft.host.markPageIndex
import me.laumss.docucraft.host.shouldReadPdfElements
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrintMarkPagesTest {
    @Test fun rejectedIndexStillReadsHandwriting() {
        assertTrue(shouldReadPdfElements(0, null))
    }

    @Test fun missingOrMalformedIndexCannotRuleOutInk() {
        for (value in listOf(null, "invalid", listOf(1, null), intArrayOf(-1), listOf(0.5))) {
            assertTrue(shouldReadPdfElements(0, markPageIndex(value)))
        }
    }

    @Test fun confirmedIndexOnlyReadsListedPages() {
        assertTrue(shouldReadPdfElements(0, markPageIndex(intArrayOf(0, 2))))
        assertFalse(shouldReadPdfElements(1, markPageIndex(listOf(0.0, 2.0))))
        assertFalse(shouldReadPdfElements(0, markPageIndex(emptyArray<Int>())))
    }
}
