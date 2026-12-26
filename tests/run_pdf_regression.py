"""Generate self-contained CTest inputs for the file-based PDF checks."""
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

import pymupdf

from verify_pdf_reflow_seams import verify


def check_seams(cli, directory):
    source = directory / 'source.pdf'
    output = directory / 'reflow.pdf'
    log = directory / 'reflow.log'
    with pymupdf.open() as doc:
        for number in range(2):
            page = doc.new_page(width=320, height=1080)
            for y in range(40, 1050, 28):
                page.insert_text((20, y), f'Page {number + 1}  Line {y}  Seam regression')
        doc.save(source)

    with log.open('wb') as trace:
        process = subprocess.run([cli, '--input', source, '--output', output,
                                  '--pdf-raster', '--pdf-trim', '--page-width', '640',
                                  '--page-height', '840'], stderr=trace)
    if process.returncode:
        raise RuntimeError(log.read_text())
    result = verify(source, output, log)
    assert result['source_pages'] == 2
    assert result['checked_page_seams'] >= 2


def check_regions(runner, directory):
    source = directory / 'source.pdf'
    cached = directory / 'cached.pdf'
    strips = directory / 'strips.pdf'
    with pymupdf.open() as doc:
        for number in range(2):
            page = doc.new_page(width=320, height=1080)
            for y in range(40, 1050, 28):
                if y % 112 == 40:
                    page.draw_rect((20, y - 14, 300, y + 3), color=None, fill=(0.8,))
                page.insert_text((24, y), f'Chapter {number + 1}  Line {y}  Cache regression')
        doc.save(source)
    images = directory / 'page images'
    images.mkdir()
    previous = images / 'previous'
    previous.write_bytes(b'keep')
    opts = json.dumps(dict(pageWidth=640, pageHeight=840, threadCount=3, pageImageDir=str(images)))
    subprocess.run([runner, source, cached, strips, opts], check=True)
    assert list(images.iterdir()) == [previous] and previous.read_bytes() == b'keep'

    with pymupdf.open(cached) as left, pymupdf.open(strips) as right:
        assert len(left) == len(right) > 2
        for index, (a, b) in enumerate(zip(left, right)):
            x = a.get_pixmap(colorspace=pymupdf.csGRAY)
            y = b.get_pixmap(colorspace=pymupdf.csGRAY)
            assert (x.width, x.height) == (y.width, y.height) == (640, 840)
            a_bytes, b_bytes = x.samples, y.samples
            assert min(a_bytes) < 128, f'blank page {index + 1}'
            delta = 0 if a_bytes == b_bytes else max(abs(i - j) for i, j in zip(a_bytes, b_bytes))
            print(f'page {index + 1} maximum difference {delta}')
            assert delta <= 1, (index + 1, delta)


def check_encode_failure(runner, directory):
    comic = sys.argv[1] == "comic"
    source = directory / ("source.cbz" if comic else "source.pdf")
    output = directory / ("result" + source.suffix)
    output.write_bytes(b"previous")
    with pymupdf.open() as doc:
        for index in range(2):
            page = doc.new_page(width=300, height=400)
            page.insert_text((50, 180), f"Image encoding test {index}")
        if comic:
            with zipfile.ZipFile(source, "w") as archive:
                for page in doc:
                    archive.writestr(f"{page.number}.png", page.get_pixmap().tobytes("png"))
        else:
            doc.save(source)
    for threads, spread in [(1, False), (3, True)]:
        opts = dict(pageWidth=480, pageHeight=640, threadCount=threads, pageCodec="jpeg",
                    splitLandscape=spread, comicTone=1, comicSkipBlank=False)
        subprocess.run([runner, source, output, json.dumps(opts)], check=True)
        assert output.read_bytes() == b"previous"
        assert set(directory.iterdir()) == {source, output}


def ink_box(page, x0, x1):
    """Rows and columns with ink between columns x0 and x1 of a rendered page."""
    pixmap = page.get_pixmap(colorspace=pymupdf.csGRAY)
    rows, cols = [], []
    samples = pixmap.samples
    for y in range(pixmap.height):
        line = samples[y * pixmap.stride + x0:y * pixmap.stride + x1]
        dark = [x for x, value in enumerate(line) if value < 128]
        if dark:
            rows.append(y)
            cols += [x0 + dark[0], x0 + dark[-1]]
    return min(rows), max(rows), min(cols), max(cols)


def check_two_up(cli, directory):
    # Raster spreads accept explicit margins below the text preset floor.
    for horizontal, vertical in [(0, 0), (20, 30), (50, 50)]:
        check_spread_margins(cli, directory, horizontal, vertical)


def check_spread_margins(cli, directory, horizontal, vertical):
    # Unequal source aspect ratios and a single final leaf.
    source = directory / f'source-{horizontal}.pdf'
    output = directory / f'two-up-{horizontal}.pdf'
    with pymupdf.open() as doc:
        for number, (w, h) in enumerate([(600, 300), (400, 300), (300, 600)]):
            page = doc.new_page(width=w, height=h)
            page.draw_rect((10, 10, 30, 30), color=None, fill=(0,))
            page.draw_rect((w - 30, h - 30, w - 10, h - 10), color=None, fill=(0,))
            page.insert_text((60, h / 2), f'Page {number + 1}', fontsize=20)
            if number == 1:
                page.insert_link({'kind': pymupdf.LINK_URI, 'from': pymupdf.Rect(60, 125, 140, 155),
                                      'uri': 'https://example.org'})
        doc.save(source)
    subprocess.run([cli, '--input', source, '--output', output, '--pdf-raster', '--pdf-trim',
                    '--split-landscape', '--page-width', '600', '--page-height', '800',
                    '--pdf-header-cut', '0', '--pdf-footer-cut', '0',
                    '--margin-left-px', str(horizontal), '--margin-right-px', str(horizontal),
                    '--margin-top-px', str(vertical), '--margin-bottom-px', str(vertical)], check=True)
    with pymupdf.open(output) as doc:
        assert len(doc) == 2
        assert all(page.rect.height == 800 for page in doc)
        assert doc[0].rect.width > 2000 and doc[1].rect.width < 600
        assert 'Page 1' in doc[0].get_text() and 'Page 2' in doc[0].get_text()
        assert 'Page 3' in doc[1].get_text()
        images = sorted(doc[0].get_image_info(), key=lambda i: i["bbox"][0])
        assert len(images) == 2 and images[0]["width"] > images[1]["width"]
        assert images[0]["bbox"][2] == images[1]["bbox"][0]
        assert images[1]["bbox"][2] == doc[0].rect.width
        link = doc[0].get_links()[0]
        assert link["from"].x0 > 1200 and link["from"].intersects(doc[0].search_for("Page 2")[0])
        for page in doc:
            width = int(page.rect.width)
            top, bottom, left, right = ink_box(page, 0, width)
            assert abs(left-horizontal) <= 2 and abs(width-1-right-horizontal) <= 2, (left, right, width)
            assert abs(top-vertical) <= 5 and abs(799-bottom-vertical) <= 5, (top,bottom)


def check_writer(writer, directory):
    jpeg = directory / 'gray.jpg'
    bitmap = pymupdf.Pixmap(pymupdf.csGRAY, pymupdf.IRect(0, 0, 1920, 2560), False)
    bitmap.clear_with(255)
    bitmap.save(jpeg)
    subprocess.run([writer, jpeg, directory / 'writer.pdf'], check=True)


if __name__ == '__main__':
    with tempfile.TemporaryDirectory() as tmp:
        cases = {'encode': check_encode_failure, 'comic': check_encode_failure,
                 'seams': check_seams, 'writer': check_writer, 'regions': check_regions,
                 'two-up': check_two_up}
        cases[sys.argv[1]](sys.argv[2], Path(tmp))
