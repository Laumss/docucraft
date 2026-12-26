"""Optional end-to-end stress check. All inputs and outputs are temporary."""
import argparse
from pathlib import Path
import re
import subprocess
from tempfile import TemporaryDirectory
import time

import pymupdf


def link(index):
    return f"https://example.org/read/{index}/" + "a" * 480


def check(cli, font, count, linked=False):
    with TemporaryDirectory() as work:
        root = Path(work)
        source, target = root / ("book.md" if linked else "book.txt"), root / "book.pdf"
        with source.open("w", encoding="utf-8") as stream:
            for index in range(count):
                label = f"R{index:06}   A short field note from the coast."
                stream.write((f"[{label}]({link(index)})" if linked else label) + "\n\n")
        start = time.monotonic()
        result = subprocess.run([cli, "--input", source, "--output", target, "--font-family", font,
                                 "--page-width", "768", "--page-height", "1024", "--font-size",
                                 "22", "--threads", "1", "--no-ruling"],
                                stderr=subprocess.PIPE, timeout=240)
        elapsed = time.monotonic() - start
        if result.returncode:
            raise RuntimeError(result.stderr[-1000:].decode("utf-8", errors="replace"))
        found = 0
        with pymupdf.open(target) as doc:
            for page in doc:
                indices = re.findall(r"R([0-9]{6})", page.get_text())
                if not indices:
                    raise ValueError(f"Page {page.number + 1} has no numbered entries")
                if linked:
                    # Match each destination to its own printed label, even when
                    # two links on the same page have been interchanged.
                    links = page.get_links()
                    boxes = {item.get("uri"): item["from"] for item in links}
                    labels = [word for word in page.get_text("words")
                              if re.fullmatch(r"R[0-9]{6}", word[4])]
                    if len(links) != len(indices) or len(labels) != len(indices):
                        raise ValueError(f"Wrong link count on page {page.number + 1}")
                    for x0, y0, x1, y1, label, *_ in labels:
                        box = boxes.get(link(int(label[1:])))
                        center = pymupdf.Point((x0 + x1) / 2, (y0 + y1) / 2)
                        if box is None or center not in box:
                            raise ValueError(f"Wrong link for {label} on page {page.number + 1}")
                for value in indices:
                    if int(value) != found:
                        raise ValueError(f"Expected entry {found}, found {value}")
                    found += 1
            if found != count:
                raise ValueError(f"Read {found} of {count} entries")
            print(f"{found} entries in order, {len(doc)} pages, {elapsed:.2f}s conversion")
        if list(root.glob(".docucraft-*")):
            raise ValueError("Staging files left behind")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cli", type=Path)
    parser.add_argument("--font-family", default="DejaVu Sans")
    parser.add_argument("--count", type=int, default=12000)
    parser.add_argument("--linked", action="store_true", help="Add and verify a long URL per entry")
    args = parser.parse_args()
    if not 1 <= args.count <= 1000000:
        parser.error("--count must be between 1 and 1000000")
    check(args.cli.resolve(), args.font_family, args.count, args.linked)
