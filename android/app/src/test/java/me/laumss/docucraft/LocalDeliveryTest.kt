package me.laumss.docucraft

import android.app.Application
import me.laumss.docucraft.companion.CompanionClient
import me.laumss.docucraft.print.IppPrintClient
import me.laumss.docucraft.print.IppPrintClient.PrintDocFormat
import me.laumss.docucraft.print.IppPrintClient.PrinterConfig
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Isolated HTTP peers. A Print-Job can only go to the ephemeral loopback listener. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], manifest=Config.NONE, application=Application::class)
class LocalDeliveryTest {
    @get:Rule val temp = TemporaryFolder()
    private val host = "127.0.0.1"

    private fun serve(reply: (String,ByteArray) -> ByteArray, run: (Int) -> Unit) {
        val server = ServerSocket(0, 4, InetAddress.getByName(host))
        val task = FutureTask {
            while (!server.isClosed) {
                val client = try { server.accept() } catch (e: SocketException) {
                    if (!server.isClosed) throw e
                    break
                }
                client.use {
                    it.soTimeout = 4000
                    val stream = DataInputStream(it.getInputStream().buffered())
                    @Suppress("DEPRECATION")
                    fun line() = requireNotNull(stream.readLine())
                    val path = line().split(" ")[1]
                    val headers = generateSequence { line() }.takeWhile { s -> s.isNotEmpty() }
                        .associate { s -> s.substringBefore(':').lowercase() to s.substringAfter(':').trim() }
                    val body = ByteArray(headers.getValue("content-length").toInt())
                    stream.readFully(body)
                    val response = reply(path,body)
                    val output = it.getOutputStream()
                    output.write("HTTP/1.1 200 OK\r\nContent-Length: ${response.size}\r\nConnection: close\r\n\r\n".toByteArray())
                    output.write(response)
                }
            }
        }
        thread(isDaemon=true) { task.run() }
        try { run(server.localPort) } finally {
            server.close()
            task.get(6,TimeUnit.SECONDS)
        }
    }

    private fun remote(label: String, reportedSize: Number, jobId: String = "job", ack: String = "job",
                       received: Number = 5, asset: String? = null) {
        val source = temp.newFile("$label.md").apply { writeText("hello") }
        val output = source.resolveSibling("$label.pdf")
        val payload = "%PDF-1.7".toByteArray()
        val font = temp.newFile("$label.ttf").apply { writeText("font") }
        val attachments = if (asset == null) emptyMap() else mapOf("font" to font, "fontSans" to font)
        val badAsset = asset != null && asset != goodAsset
        val calls = mutableListOf<String>()
        val invalid = badAsset || jobId != "job" || ack != "job" || received != 5 || reportedSize != payload.size
        serve({ path,data ->
            calls.add(path.substringAfterLast('/'))
            when (path) {
                "/api/v1/jobs" -> """{"id":"job"}""".toByteArray()
                "/api/v1/jobs/job/assets/font" -> {
                    assertArrayEquals(font.readBytes(),data)
                    requireNotNull(asset).toByteArray()
                }
                "/api/v1/jobs/job/input" -> {
                    assertArrayEquals(source.readBytes(),data)
                    """{"id":"$ack","receivedBytes":$received}""".toByteArray()
                }
                "/api/v1/jobs/job" -> """{"id":"$jobId","status":"completed","outputReady":true,"outputBytes":$reportedSize}""".toByteArray()
                "/api/v1/jobs/job/output" -> payload
                "/api/v1/jobs/job/cancel" -> "{}".toByteArray()
                else -> error(path)
            }
        }) { port ->
            val peer = CompanionClient.Peer("PC",host,port,"desk","test",1,emptySet())
            val result = runCatching {
                CompanionClient.submit(peer,source,output,"pdf",JSONObject(),attachments,{false}) { _,_ -> }
            }
            if (invalid) {
                assertFalse("Mismatched job delivered",output.exists())
                assertTrue(result.isFailure)
                assertTrue(temp.root.listFiles()!!.none { it.name.endsWith(".part") })
            } else {
                result.getOrThrow()
                assertArrayEquals(payload,output.readBytes())
            }
        }
        if (badAsset) assertEquals(listOf("jobs","font","cancel"),calls)
    }

    private val goodAsset = """{"ok":true,"slot":"font","bytes":4}"""

    @Test fun matchingFontReceiptAllowsUpload() = remote("matching",8,asset=goodAsset)
    @Test fun wrongFontSlotStopsBeforeDocument() =
        remote("alias",8,asset="""{"ok":true,"slot":"background","bytes":4}""")
    @Test fun failedFontReceiptStopsBeforeDocument() =
        remote("rejected",8,asset="""{"ok":false,"slot":"font","bytes":4}""")
    @Test fun shortFontReceiptStopsBeforeDocument() =
        remote("incomplete",8,asset="""{"ok":true,"slot":"font","bytes":3}""")
    @Test fun fractionalSizesAreNotRoundedDown() {
        remote("fractionIn",8,received=5.5)
        remote("fractionOut",8.5)
    }

    @Test fun correctDownloadIsPublished() = remote("success",8)
    @Test fun changedResultLengthIsNotPublished() = remote("short",9)
    @Test fun wrongStatusIdIsNotPublished() = remote("different",8,"another")

    @Test fun wrongInputIdIsNotPublished() = remote("input",8,ack="another")
    @Test fun wrongInputSizeIsNotPublished() = remote("size",8,received=3)

    @Test fun printerFormatRetryPreservesRefusalAndReasons() {
        var calls = 0
        serve({ _,data ->
            assertEquals(11,data[3].toInt())
            val bytes = ByteArrayOutputStream()
            DataOutputStream(bytes).use { out ->
                out.writeShort(0x0101)
                out.writeShort(0)
                out.write(data,4,4)
                out.writeByte(4)
                if (++calls == 1) {
                    out.writeByte(0x22)
                    out.writeUTF("printer-is-accepting-jobs")
                    out.writeShort(1)
                    out.writeByte(0)
                    out.writeByte(0x44)
                    out.writeUTF("printer-state-reasons")
                    out.writeUTF("media-empty")
                } else {
                    out.writeByte(0x49)
                    out.writeUTF("document-format-supported")
                    out.writeUTF("image/urf")
                }
                out.writeByte(3)
            }
            bytes.toByteArray()
        }) { port ->
            val caps = IppPrintClient.queryPrinterCapsBlocking(PrinterConfig(host,port))
            assertEquals(false,caps.acceptingJobs)
            assertEquals(listOf("media-empty"),caps.stateReasons)
            assertEquals(listOf("image/urf"),caps.documentFormats)
        }
    }

    @Test fun corruptValidationIsNotAnUnavailableValidationService() {
        for (badId in listOf(true,false)) {
            serve({ _,data ->
                assertEquals(4,data[3].toInt())
                val response = data.copyOf(9)
                response[3] = 0
                if (badId) response[7] = (data[7].toInt() xor 1).toByte()
                response[8] = if (badId) 3 else 1
                response
            }) { port ->
                val result = runCatching {
                    IppPrintClient.negotiateJobPlan(PrinterConfig(host,port),null,null,
                        "test","iso_a4_210x297mm","one-sided",false)
                }
                assertTrue("Invalid validation reply was accepted",result.isFailure)
            }
        }
    }

    @Test fun printConfirmationMustBelongToTheSubmittedJob() {
        val pdf = temp.newFile("test.pdf").apply { writeText("%PDF-1.7") }
        for (match in listOf(true,false)) {
            serve({ path,data ->
                assertEquals("/ipp/print",path)
                assertEquals(2,data[3].toInt())
                assertArrayEquals(pdf.readBytes(),data.takeLast(8).toByteArray())
                val response = data.copyOf(9)
                response[2] = 0
                response[3] = 0
                if (!match) response[7] = (data[7].toInt() xor 1).toByte()
                response[8] = 3
                response
            }) { port ->
                val result = runCatching {
                    IppPrintClient.printDocumentFile(PrinterConfig(host,port),pdf,PrintDocFormat.PDF)
                }
                if (match) result.getOrThrow() else assertTrue("Wrong response id",result.isFailure)
            }
        }
    }
}
