package me.laumss.docucraft

import android.app.Application
import me.laumss.docucraft.common.Strings
import me.laumss.docucraft.print.IppPrintClient.PrintDocFormat
import me.laumss.docucraft.print.IppPrintClient.PrinterCaps
import me.laumss.docucraft.print.IppPrintClient.PrinterConfig
import me.laumss.docucraft.print.printTargetFor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
class PrinterPreflightTest {
    private val ctx = RuntimeEnvironment.getApplication()
    private val endpoint = PrinterConfig("127.0.0.1")
    // Real printer reported this combination while still accepting a URF Validate-Job.
    private val empty = PrinterCaps(
        endpoint = endpoint,
        documentFormats = listOf("application/octet-stream","image/urf","application/PCLm"),
        sides = listOf("one-sided"), printerResolutions = listOf(300), state = 5,
        stateReasons = listOf("toner-low-report","media-empty"), acceptingJobs = false,
    )

    @Test fun unavailablePrinterStopsBeforeRenderingWithSpecificReason() {
        for ((reason,key) in listOf("media-empty" to "printer_out_of_paper",
            "media-needed-error" to "printer_out_of_paper", "cover-open" to "printer_cover_open",
            "media-jam-error" to "printer_paper_jam", "paused" to "printer_not_accepting")) {
            val failure = assertThrows(IllegalStateException::class.java) {
                printTargetFor(ctx,endpoint,empty.copy(stateReasons=listOf("toner-low-report",reason)))
            }
            assertEquals(Strings.t(key),failure.message)
        }
    }

    @Test fun unknownReadinessAndNonblockingWarningsStillAllowNegotiation() {
        for (available in listOf(true,null)) {
            val ready = empty.copy(acceptingJobs=available,state=3,stateReasons=listOf("toner-low-report"))
            assertEquals(PrintDocFormat.APPLE_URF,printTargetFor(ctx,endpoint,ready).primaryFormat)
        }
        assertNotNull(printTargetFor(ctx,endpoint,null))
    }

    @Test fun chunkedResponseRequiresTerminatingChunkAndValidSizes() {
        val ok = "3;test=1\r\nabc\r\n1\r\nd\r\n0\r\nX-Trace: test\r\n\r\n"
        assertEquals("abcd",read(ok))
        for (invalid in listOf("3\r\nabc\r\n","3\r\nabc\r\nno\r\n\r\n",
            "+3\r\nabc\r\n0\r\n\r\n","-0\r\n\r\n","0\n\n",
            "3\r\nabc\r\r\n0\r\n\r\n","3\r\nabcX\r\n0\r\n\r\n","3\r\nabc\r\n0\r\n")) {
            assertTrue("Accepted incomplete HTTP chunk framing",runCatching { read(invalid) }.isFailure)
        }
    }

    private fun read(raw: String) = me.laumss.docucraft.print.readChunked(raw.byteInputStream()).decodeToString()
}
