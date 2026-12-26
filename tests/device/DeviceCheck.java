import android.graphics.Bitmap;
import android.graphics.Color;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CancellationException;
import org.json.JSONObject;
import me.laumss.docucraft.common.Dirs;
import me.laumss.docucraft.convert.ConversionSession;
import me.laumss.docucraft.convert.DocConverter;
import me.laumss.docucraft.print.IppCodecKt;
import me.laumss.docucraft.print.IppPrintClient;
import me.laumss.docucraft.print.IppPrintClient.PrinterConfig;
import me.laumss.docucraft.print.IppTransportKt;
import me.laumss.docucraft.print.PwgRasterEncoder;
import me.laumss.docucraft.print.PwgRasterEncoder.RasterFormat;

/** Run only in a fresh ADB scratch directory using the DEX and JNI library of the package. */
public final class DeviceCheck {
    private static final String A4 = "iso_a4_210x297mm";

    private static void verify(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void inspectPrinter(String ip) throws Exception {
        var endpoint = new PrinterConfig(ip, 631, "/ipp/print", false);
        var request = IppCodecKt.buildPrinterAttributesRequest(endpoint, true);
        var response = IppCodecKt.decodeIppMessage(IppTransportKt.sendSmallIppRequest(endpoint, request));
        verify(response.getStatusCode() <= 255, "Get-Printer-Attributes failed");
        var caps = IppCodecKt.decodeCaps(endpoint, response);
        System.out.println("Printer formats=" + caps.getDocumentFormats() + " media=" + caps.getMedia()
            + " state=" + caps.getState() + " reasons=" + caps.getStateReasons()
            + " accepting=" + caps.getAcceptingJobs());
        // Negotiation may send Validate-Job. No print payload, queue action or Print-Job.
        try {
            var plan = IppPrintClient.INSTANCE.negotiateJobPlan(endpoint, caps, null,
                "DocuCraft preflight", A4, "one-sided", false, 300, false);
            verify(!Boolean.FALSE.equals(caps.getAcceptingJobs()), "Refusing printer was treated as ready");
            System.out.println("Proposed format " + plan.getFormat() + ", no job submitted");
        } catch (IllegalStateException refused) {
            if (!Boolean.FALSE.equals(caps.getAcceptingJobs())) throw refused;
            System.out.println("Submission blocked: " + refused.getMessage());
        }
    }

    private static void checkPixels(Bitmap page, String mode) {
        int ink = 0;
        int samples = 0;
        for (int y = 0; y < page.getHeight(); y += 10) for (int x = 0; x < page.getWidth(); x += 10) {
            samples++;
            if (Color.red(page.getPixel(x, y)) < 128) ink++;
        }
        verify(ink > 0 && ink < samples, "Blank " + mode + " preview");
    }

    private static void render(JSONObject options) {
        var core = DocConverter.INSTANCE;
        Bitmap page = Bitmap.createBitmap(720, 960, Bitmap.Config.ARGB_8888);
        try {
            String params = options.toString();
            page.eraseColor(Color.WHITE);
            verify(core.nativePreviewText(params, "zh", page) > 0, "Text sample failed");
            checkPixels(page, "Text");
            page.eraseColor(Color.WHITE);
            verify(core.nativePreviewPdfTone(params, page) > 0, "Raster sample failed");
            checkPixels(page, "Raster");
            page.eraseColor(Color.WHITE);
            verify(core.nativePreviewComic(params, 0, page) > 1, "Comic sample failed");
            checkPixels(page, "Comic");
            for (RasterFormat format : RasterFormat.values()) {
                var setup = new PwgRasterEncoder.PageSetup(720, 960, 300, 173, 230, "", false, format,
                    PwgRasterEncoder.PixelMode.SGRAY_8, "one-sided", PwgRasterEncoder.SheetBack.NORMAL, 1);
                var data = PwgRasterEncoder.INSTANCE.encodeToBytes(Collections.singletonList(page.copy(page.getConfig(), false)), setup);
                var header = format == RasterFormat.PWG ? "RaS2" : "UNIRAST\0";
                verify(data.length > (format == RasterFormat.PWG ? 1800 : 44)
                    && new String(data, 0, header.length(), StandardCharsets.US_ASCII).equals(header),
                    "Invalid raster stream");
                System.out.println(format + " local bytes=" + data.length);
            }
        } finally {
            page.recycle();
        }
    }

    private static void cancelThenRetry(File root, JSONObject options) throws Exception {
        var source = new File(root, "sample.md");
        var output = new File(root, "sample.pdf");
        var pages = new File(root, "pages");
        verify(pages.mkdir(), "Missing scratch directory");
        var prior = new File(pages, "prior");
        var original = new byte[]{1,2,3};
        Files.write(prior.toPath(), original);
        Files.write(source.toPath(), "# River\n\nEnergy $E=mc^2$\n".getBytes(StandardCharsets.UTF_8));
        options.put("pageImageDir", pages.getAbsolutePath());
        var session = new ConversionSession();
        var ticket = session.start();
        var core = DocConverter.INSTANCE;
        try {
            core.convert(source, output, options, ticket, (stage, pct) -> {
                if (stage == 4 && pct == 100) session.cancel();
            });
            throw new AssertionError("Cancellation was ignored");
        } catch (CancellationException expected) {
            verify(!output.exists() && pages.list().length == 1
                && Arrays.equals(original, Files.readAllBytes(prior.toPath())), "Partial result published");
        }
        session.finish(ticket, null);
        core.convert(source, output, options, session.start(), null);
        verify(output.length() > 0 && pages.list().length == 2, "Retry failed");
        System.out.println("Cancel, cache isolation and retry passed");
    }

    private static void run(String[] args) throws Exception {
        var root = new File(args[0]);
        System.load(new File(root, "libdocucraft_jni.so").getAbsolutePath());
        Dirs.INSTANCE.init(root.getAbsolutePath());
        var options = new JSONObject().put("fontPath", "/system/fonts/Roboto-Regular.ttf")
            .put("fontPathFallback", "/system/fonts/NotoSansCJK-Regular.ttc")
            .put("pageWidth", 720).put("pageHeight", 960).put("fontSize", 36);
        render(options);
        cancelThenRetry(root, options);
        if (args.length == 2) inspectPrinter(args[1]);
    }

    public static void main(String[] args) {
        try {
            run(args);
            System.out.println("Device checks passed");
        } catch (Throwable failure) {
            failure.printStackTrace(System.err);
            System.exit(1);
        }
    }
}
