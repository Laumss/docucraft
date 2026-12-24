package me.laumss.docucraft

import me.laumss.docucraft.print.IppPrintClient
import me.laumss.docucraft.print.IppPrintClient.PrintDocFormat.*
import me.laumss.docucraft.print.PwgRasterEncoder
import me.laumss.docucraft.print.PwgRasterEncoder.RasterFormat
import me.laumss.docucraft.print.PwgRasterEncoder.SheetBack
import me.laumss.docucraft.print.PwgRasterEncoder.BackTransform
import me.laumss.docucraft.print.PwgRasterEncoder.StreamWriter
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream

class PrintProtocolTest {
    @Test fun formatOrderRespectsRasterLimitsAndRotation() {
        val caps = IppPrintClient.PrinterCaps(documentFormats = listOf(PWG_RASTER.mimeType, APPLE_URF.mimeType,
            PDF.mimeType), pwgResolutions = listOf(300), urfResolutions = listOf(300))
        assertEquals(listOf(PWG_RASTER, APPLE_URF, PDF), caps.candidateFormats(requestedDpi = 600))
        assertEquals(PDF, caps.candidateFormats(requestedDpi = 600, allowPdfPromotion = true).first())
    }

    @Test fun ippResponseIgnoresUnsupportedAndUnknownValues() {
        val data = ByteArrayOutputStream()
        DataOutputStream(data).use { stream ->
            stream.writeLong(0x0101000000000001L)
            fun attr(group: Int, tag: Int, value: String) {
                stream.writeByte(group)
                stream.writeByte(tag)
                stream.writeUTF("document-format-supported")
                stream.writeUTF(value)
            }
            attr(5, 0x49, PDF.mimeType)
            attr(4, 0x13, "")
            attr(4, 0x49, APPLE_URF.mimeType)
            stream.writeByte(3)
        }
        val parsed = IppPrintClient.parseIppMessage(data.toByteArray())
        val caps = IppPrintClient.buildCaps(IppPrintClient.PrinterConfig("localhost"), parsed)
        assertEquals(listOf(APPLE_URF.mimeType), caps.documentFormats)
    }

    @Test fun pclmScalingAndMarginCapsAreRequestedAndRead() {
        val request = String(IppPrintClient.printerAttributesRequest(IppPrintClient.PrinterConfig("localhost")),
            Charsets.ISO_8859_1)
        for (name in listOf("pclm-source-resolution-supported", "pclm-strip-height-preferred",
                "print-scaling-supported", "print-scaling-default", "media-left-margin-supported")) {
            assertTrue(name, name in request)
        }
        val data = ByteArrayOutputStream()
        DataOutputStream(data).use { stream ->
            stream.writeLong(0x0101000000000001L)
            stream.writeByte(4)
            fun resolution(name: String, dpi: Int) {
                stream.writeByte(0x32)
                stream.writeUTF(name)
                stream.writeShort(9)
                stream.writeInt(dpi)
                stream.writeInt(dpi)
                stream.writeByte(3)
            }
            fun integer(name: String, value: Int) {
                stream.writeByte(0x21)
                stream.writeUTF(name)
                stream.writeShort(4)
                stream.writeInt(value)
            }
            fun keyword(name: String, value: String) {
                stream.writeByte(0x44)
                stream.writeUTF(name)
                stream.writeUTF(value)
            }
            resolution("pclm-source-resolution-supported", 300)
            resolution("", 600)
            resolution("pclm-source-resolution-default", 600)
            integer("pclm-strip-height-preferred", 16)
            keyword("pclm-compression-method-preferred", "flate")
            keyword("print-scaling-supported", "auto")
            keyword("", "none")
            keyword("print-scaling-default", "auto")
            integer("media-top-margin-supported", 423)
            integer("media-left-margin-supported", 423)
            integer("", 0)
            stream.writeByte(3)
        }
        val caps = IppPrintClient.buildCaps(IppPrintClient.PrinterConfig("localhost"),
            IppPrintClient.parseIppMessage(data.toByteArray()))
        assertEquals(listOf(300, 600), caps.pclmResolutions)
        assertEquals(600, caps.pclmResolutionDefault)
        assertEquals(16, caps.pclmStripHeight)
        assertEquals(listOf("flate"), caps.pclmCompression)
        assertEquals(listOf("auto", "none"), caps.printScaling)
        assertEquals("auto", caps.printScalingDefault)
        assertEquals(mapOf("top" to listOf(423), "left" to listOf(423, 0)), caps.mediaMargins)
    }

    @Test fun pwgAndUrfHeadersAndBacksideOrientation() {
        for (format in RasterFormat.entries) {
            val setup = PwgRasterEncoder.paperToSetup("A4", format = format, totalPages = 2,
                sides = "two-sided-long-edge", sheetBack = SheetBack.FLIPPED)
            assertTrue(setup.backTransformForSheet(0).isIdentity)
            assertEquals(BackTransform(flipY = true), setup.backTransformForSheet(1))
            val out = ByteArrayOutputStream()
            val writer = StreamWriter(out, setup)
            writer.beginPage()
            if (format == RasterFormat.PWG) {
                assertEquals(1800, out.size())
                assertEquals("RaS2", out.toString("ISO-8859-1").take(4))
            } else {
                assertEquals(44, out.size())
                assertEquals("UNIRAST\u0000", out.toString("ISO-8859-1").take(8))
                assertEquals(2, out.toByteArray()[11].toInt())
            }
        }
    }

    @Test fun truncatedReplyIsNotAConfirmation() {
        val truncated = listOf(byteArrayOf(), byteArrayOf(1, 1, 0, 0), byteArrayOf(1, 1, 0, 0, 0, 0, 0, 1))
        for (response in truncated) {
            assertThrows(IllegalArgumentException::class.java) { IppPrintClient.parseIppMessage(response) }
        }
    }

    @Test fun rejectedMediaCollectionCannotSetReadyPaper() {
        val data = ByteArrayOutputStream()
        DataOutputStream(data).use { stream ->
            stream.writeLong(0x0101000000000001L)
            stream.writeByte(5)
            stream.writeByte(0x34)
            stream.writeUTF("media-col-ready")
            stream.writeShort(0)
            listOf("x-dimension" to 21000, "y-dimension" to 29700).forEach { (name, value) ->
                stream.writeByte(0x4a)
                stream.writeShort(0)
                stream.writeUTF(name)
                stream.writeByte(0x21)
                stream.writeShort(0)
                stream.writeShort(4)
                stream.writeInt(value)
            }
            stream.writeByte(0x37)
            stream.writeInt(0)
            stream.writeByte(3)
        }
        val parsed = IppPrintClient.parseIppMessage(data.toByteArray())
        assertNull(IppPrintClient.buildCaps(IppPrintClient.PrinterConfig("localhost"), parsed).media)
    }
}
