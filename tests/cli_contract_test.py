"""Exercise the real CLI, including cancellation and existing-output protection."""
from pathlib import Path
from tempfile import TemporaryDirectory
import hashlib
import os
import signal
import struct
import subprocess
import sys
import unittest
import zipfile

import pymupdf

CLI = Path(sys.argv.pop(1)).resolve()
FONT = Path("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf")
SIZE = ["--page-width", "510", "--page-height", "680"]

def run(*args, code=0, env=None):
    r = subprocess.run([CLI, *args], capture_output=True, timeout=35, env=env)
    if r.returncode != code:
        raise AssertionError((r.returncode, args, r.stderr[:280]))
    return r

def artwork():
    with pymupdf.open() as doc:
        p = doc.new_page(width=200, height=280)
        p.draw_rect((12, 12, 100, 200), fill=(0.35,))
        return p.get_pixmap().tobytes("png")

def ebook(fixed):
    html = b"<body><p>Reading by the shore.</p><img recindex=1></body>"
    head = bytearray(280)
    struct.pack_into(">HHIHHI", head, 0, 1, 0, len(html), 1, 4096, 0)
    struct.pack_into(">4sIIIII", head, 16, b"MOBI", 264, 2, 65001, 1, 6)
    struct.pack_into(">I", head, 108, 2)
    if fixed:
        struct.pack_into(">I", head, 128, 64)
        head += struct.pack(">4sIIII4s", b"EXTH", 24, 1, 122, 12, b"true")
    data = bytearray(104)
    struct.pack_into(">8s", data, 60, b"BOOKMOBI")
    struct.pack_into(">H", data, 76, 3)
    for i, record in enumerate([head, html, artwork()]):
        struct.pack_into(">II", data, 78 + 8*i, len(data), i)
        data += record
    return data

class CliContract(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.out = self.root / "成品.pdf"
        self.out.write_bytes(b"previous")
        self.src = self.root / "sample.md"
        self.src.write_text("# The coast\n\nA study of waves.", encoding="utf-8")

    def test_info(self):
        self.assertRegex(run("--version").stdout, rb"docucraft-cli \d+\.")
        self.assertIn(b"--preview-text", run("--help").stdout)

    @unittest.skipUnless(FONT.exists(), "DejaVu fixture required")
    def test_family(self):
        fonts = run("--list-fonts", "dejavu sans").stdout
        self.assertIn(b"Family: DejaVu Sans\n", fonts)
        self.assertNotIn(b"Family: DejaVu Serif", fonts)
        fallback = run("--list-fonts", "DejaVu Sans", env={**os.environ, "PATH": ""})
        self.assertIn(b"Family: DejaVu Sans\n", fallback.stdout)
        r = run("--input", self.src, "--output", self.out, "--font-family",
                "DejaVu Sans", "--job-id", "gui", "--margin-left-px", "60", *SIZE)
        self.assertIn(b"[gui] done 100%", r.stderr)
        self.assertIn(str(FONT).encode(), r.stderr)
        self.assertTrue(self.out.read_bytes().startswith(b"%PDF"))

    def test_samples(self):
        def sample(flag, *extra):
            run(flag, self.out, *SIZE, *extra)
            magic, wh, m, data = self.out.read_bytes().split(b"\n", 3)
            self.assertEqual((magic, wh, m), (b"P5", b"510 680", b"255"))
            self.assertEqual(len(data), 510 * 680)
            self.assertGreater(max(data), min(data))
            return data
        text = sample("--preview-text", "--locale", "en")
        self.assertEqual(text, sample("--preview-sample", "--locale", "en"))
        self.assertNotEqual(text, sample("--preview-text", "--vertical"))
        tone = sample("--preview-pdf-tone")
        self.assertNotEqual(tone, sample("--preview-pdf-tone", "--pdf-fill-tone", "1"))
        cover = sample("--preview-comic")
        self.assertNotEqual(cover, sample("--preview-comic", "--page-index", "1"))

    def test_preview_path_and_failure(self):
        art = self.root / "灰 阶.png"
        art.write_bytes(artwork())
        run("--preview-text", self.out, *SIZE)
        original = self.out.read_bytes()
        run("--preview-text", self.out, "--background", art, *SIZE)
        self.assertNotEqual(original, self.out.read_bytes())
        previous = self.out.read_bytes()
        run("--preview-comic", self.out, "--page-index", "9999", *SIZE, code=7)
        self.assertEqual(previous, self.out.read_bytes())
        self.assertFalse(list(self.root.glob(".docucraft-*")))

    @unittest.skipUnless(FONT.exists(), "DejaVu fixture required")
    def test_link_across_pages_and_repeated_table_target(self):
        target = "https://example.org/" + "a" * 140
        table = "https://example.org/table"
        self.src.write_text(
            f"[Start {'caption ' * 420}end]({target})\n\n"
            f"| Heading | B |\n|---|---|\n| [Cell]({table}) | [Other]({table}) |\n",
            encoding="utf-8")
        for flags in [(), ("--vertical",)]:
            with self.subTest(flags=flags):
                run("--input", self.src, "--output", self.out, "--font", FONT,
                    "--font-size", "22", "--no-ruling", *SIZE, *flags)
                with pymupdf.open(self.out) as doc:
                    urls = [[item.get("uri") for item in page.get_links()] for page in doc]
                    self.assertGreater(sum(target in group for group in urls), 1)
                    self.assertTrue(all(group == [target] for group in urls[:-1]))
                    self.assertEqual(urls[-1].count(table), 1)

    def test_comic_resize_without_tone_or_dither(self):
        book = self.root / "comic.cbz"
        output = self.root / "result.cbz"
        with zipfile.ZipFile(book, "w") as archive:
            archive.writestr("page.png", artwork())
        for flags in [(), ("--comic-keep-blank",)]:
            run("--input", book, "--output", output, "--resize", "120x160", *flags)
            with zipfile.ZipFile(output) as archive:
                page = pymupdf.Pixmap(archive.read(archive.namelist()[0]))
                self.assertEqual((page.width, page.height), (120, 160))

    def test_untrimmed_scan_keeps_margins_and_blank_page(self):
        source = self.root / "off-center.pdf"
        with pymupdf.open() as doc:
            p = doc.new_page(width=200, height=280)
            p.insert_image(p.rect, stream=artwork())
            doc.new_page(width=200, height=280)
            doc.save(source)
        for flags in [(), ("--pdf-landscape",), ("--pdf-header-cut", "10", "--pdf-footer-cut", "5")]:
            result = run("--input", source, "--output", self.out, *SIZE,
                         "--pdf-raster", "--pdf-no-trim", *flags)
            expected = b"0.00,28.00,200.00,266.00" if "--pdf-header-cut" in flags else b"0.00,0.00,200.00,280.00"
            self.assertEqual(2, result.stderr.count(b"cropPt=" + expected))
            if not flags:
                with pymupdf.open(self.out) as doc:
                    self.assertEqual(2, len(doc))

    def test_parallel_pdf_and_comic_keep_page_order(self):
        source = self.root / "scans.pdf"
        with pymupdf.open() as doc:
            for i in range(6):
                p = doc.new_page(width=200, height=260)
                p.draw_rect((12 + i * 8, 20, 150, 240), fill=(0.12 * i,))
                pixels = p.get_pixmap().tobytes("png")
                p.insert_image(p.rect, stream=pixels)
            doc.save(source)

        def convert(threads, *flags):
            result = run("--input", source, "--output", self.out, *SIZE,
                         "--threads", str(threads), "--reverse-pages", *flags)
            if "--pdf-no-trim" in flags:
                self.assertNotIn(b"stage=safe-breaks ", result.stderr)
            with pymupdf.open(self.out) as doc:
                self.assertGreater(len(doc), 1)
                return [(page.read_contents(), doc.xref_stream_raw(page.get_images()[0][0]))
                        for page in doc]

        for flags in [("--pdf-raster", "--pdf-trim"), ("--pdf-raster", "--pdf-no-trim"),
                      ("--comic", "--resize", "120x160"), ("--comic", "--comic-spread", "ltr")]:
            with self.subTest(flags=flags):
                self.assertEqual(convert(1, *flags), convert(4, *flags))

    def test_damaged_ebook_detection(self):
        book = self.root / "damaged.mobi"
        for damage in ("palmdoc", "flow", "skeleton"):
            with self.subTest(damage=damage):
                data = ebook(False)
                header, body = (struct.unpack_from(">I", data, pos)[0] for pos in (78, 86))
                if damage == "palmdoc":
                    struct.pack_into(">H", data, header, 2)
                    data[body:body+2] = b"\x80\x40"
                else:
                    struct.pack_into(">I", data, header + 36, 8)
                    field = 192 if damage == "flow" else 252
                    struct.pack_into(">I", data, header + field, 2)
                book.write_bytes(data)
                run("--input", book, "--output", self.out, code=2)
                self.assertEqual(self.out.read_bytes(), b"previous")
                self.assertFalse(run("--detect-mode", book, code=2).stdout)

    def test_protected_ebook(self):
        data = ebook(False)
        offset = struct.unpack_from(">I", data, 78)[0]
        struct.pack_into(">H", data, offset + 12, 2)
        book = self.root / "DRM.azw3"
        book.write_bytes(data)
        self.assertFalse(run("--detect-mode", book, code=9).stdout)
        run("--azw3", book, "--output", self.out, code=9)
        self.assertEqual(self.out.read_bytes(), b"previous")

    def test_invalid_options(self):
        for args in [("--page-width", "100oops"), ("--font-size", "nan"),
                     ("--resize", "abx12"), ("--job-id", "bad]\n"),
                     ("--preview-pdf-tone", self.out)]:
            with self.subTest(args=args):
                run("--input", self.src, "--output", self.out, *args, code=2)
                self.assertEqual(self.out.read_bytes(), b"previous")

    def test_docx_alias(self):
        book = self.root / "Letter.docx"
        with zipfile.ZipFile(book, "w") as doc:
            doc.writestr("word/document.xml", '<w:document xmlns:w="w"><w:body><w:p>'
                         '<w:r><w:t>Dear reader</w:t></w:r></w:p></w:body></w:document>')
        run("--docx", book, "--extract", self.root / "x")
        self.assertIn("Dear reader", (self.root / "x/source.json").read_text(encoding="utf-8"))

    @unittest.skipUnless(FONT.exists(), "DejaVu fixture required")
    def test_mode_override(self):
        out = self.root / "成品.cbz"
        for ext in ("mobi", "prc", "azw3", "kf8"):
            book = self.root / ("book." + ext)
            for fixed in (False, True):
                book.write_bytes(ebook(fixed))
                self.assertEqual(run("--detect-mode", book).stdout.strip(),
                                 b"comic" if fixed else b"text")
                for arg, comic in [([], fixed), (["--text"], False), (["--comic"], True)]:
                    run("--mobi", book, "--output", out, "--font", FONT, *SIZE, *arg)
                    self.assertEqual(zipfile.is_zipfile(out), comic)
                    self.assertEqual(out.read_bytes().startswith(b"%PDF"), not comic)

    @unittest.skipUnless(os.name == "posix" and FONT.exists(), "POSIX with DejaVu")
    def test_cancel(self):
        self.src.write_text("The waves. " * 45000, encoding="utf-8")
        pages = self.root / "pages"
        pages.mkdir()
        for i in range(20):
            (pages / f"{i}.png").write_bytes(artwork())
        for args, marker in [(["--input", self.src, "--font", FONT, "--threads", "1"], b"[cli] parse"),
                             (["--print", "--input", pages], b"PROGRESS stage=2")]:
            with self.subTest(marker=marker):
                with subprocess.Popen([CLI, *args, "--output", self.out], stderr=subprocess.PIPE) as p:
                    for line in p.stderr:
                        if marker in line:
                            p.send_signal(signal.SIGINT)
                            break
                    _, rest = p.communicate(timeout=20)
                    self.assertEqual(p.returncode, 8, rest[-400:])
                self.assertEqual(self.out.read_bytes(), b"previous")
                self.assertFalse(list(self.root.glob(".docucraft-*")))

    @unittest.skipIf(os.environ.get("DOCUCRAFT_HAS_OCR") == "0", "Build without an OCR backend")
    def test_remote_ocr_identity(self):
        cache = self.root / "cache"
        with pymupdf.open() as doc:
            page = doc.new_page(width=210, height=300)
            page.insert_text((25, 150), "Town by the sea")
            data = doc.tobytes()
        for name, payload in [("first", data), ("retry", data), ("changed", data+b" ")]:
            src = self.root / (name + ".pdf")
            src.write_bytes(payload)
            run("--input", src, "--output", self.out, "--pdf-ocr", "--ocr-by-content",
                "--ocr-cache", cache, *SIZE)
            self.assertTrue(cache.is_dir(), "Expected OCR cache was not created")
            keys = {f.read_bytes().splitlines()[0].split()[-1] for f in cache.glob("*.ocr")}
            self.assertIn(hashlib.sha256(payload).hexdigest().encode(), keys)
            self.assertEqual(len(keys), 2 if name == "changed" else 1)

    def test_annotations(self):
        pdf = self.root / "笔记.pdf"
        with pymupdf.open() as doc:
            doc.new_page(width=420, height=600)
            doc.save(pdf)
        packet = self.root / "笔迹.hcan"
        header = struct.pack(">4s6I", b"HCAN", 2, 1, 0, 420, 600, 1)
        stroke = struct.pack(">IIfI3sII4fI", 1, 0x222222, 3.0, 3, b"abc", 1, 2,
                             30., 40., 90., 100., 0)
        args = ["--input", pdf, "--output", self.out, "--annotation-packet", packet,
                "--annotation-author", "Reader", "--marker-opacity", "0.4"]
        packet.write_bytes(header)
        run(*args, code=2)
        self.assertEqual(self.out.read_bytes(), b"previous")
        packet.write_bytes(header + stroke)
        run(*args)
        with pymupdf.open(self.out) as doc:
            page = doc[0]
            mark = page.first_annot
            self.assertEqual(mark.type[1], "Ink")
            self.assertEqual(mark.info["title"], "Reader")
            self.assertEqual(len(mark.vertices[0]), 2)

    def test_ink_on_centered_rotated_pages(self):
        pdf = self.root / "rotated.pdf"
        packet = self.root / "ink.hcan"
        data = bytearray(struct.pack(">4sII", b"HCAN", 3, 8))
        with pymupdf.open() as doc:
            for i in range(8):
                angle = (i % 4) * 90
                w, h = (240, 400) if angle % 180 else (400, 240)
                page = doc.new_page(width=w + 40, height=h + 50)
                page.set_cropbox(pymupdf.Rect(10, 20, w + 10, h + 20))
                page.set_rotation(angle)
                data.extend(struct.pack(">6IfII", i, 400, 300, 1, 10, 0xff0000, 10., 0, 1))
                data.extend(struct.pack(">I6fI", 3, 100, 70, 300, 70, 300, 185, int(i >= 4)))
                if i >= 4:
                    data.extend(struct.pack(">I12f", 6, 95, 65, 305, 65, 305, 190,
                                            295, 190, 295, 75, 95, 75))
            doc.save(pdf)
        data.extend(struct.pack(">II", 0, 0))
        packet.write_bytes(data)
        run("--input", pdf, "--output", self.out, "--annotation-packet", packet)
        with pymupdf.open(self.out) as doc:
            self.assertEqual(len(doc), 8)
            for p in doc:
                with self.subTest(page=p.number, angle=p.rotation):
                    ink = p.first_annot
                    self.assertEqual(ink.type[1], "Ink")
                    points = [pymupdf.Point(v) * p.rotation_matrix for v in ink.vertices[0]]
                    self.assertEqual([(round(v.x), round(v.y)) for v in points],
                                     [(100, 40), (300, 40), (300, 155)])
                    pm = p.get_pixmap()
                    for x, y in [(100, 40), (200, 40), (300, 40), (300, 150)]:
                        self.assertLess(pm.pixel(x, y)[1], 100)
                    self.assertEqual(pm.pixel(100, 150), (255, 255, 255))

    def test_print(self):
        image = self.root / "图.png"
        image.write_bytes(artwork())
        r = run("--print", "--input", image, "--output", self.out, "--print-dpi", "96")
        self.assertIn(b"PROGRESS stage=4 percent=100", r.stderr)
        self.assertTrue(self.out.read_bytes().startswith(b"%PDF"))

if __name__ == "__main__":
    unittest.main()
