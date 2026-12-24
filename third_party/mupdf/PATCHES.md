# Patched MuPDF SDK

DocuCraft uses MuPDF 1.24.10 under AGPL-3.0-or-later. Run `scripts/setup_deps.py` to fetch and patch the upstream source.

The patches apply with plain `git apply` (no `--recount`, which rejects 0001 on a clean tree) in name order.

## HTML float patch

`patches/0001-html-css-float.patch` adds the subset of CSS floating needed by reflowable EPUB books:

- parses `float: left`, `float: right`, and `float: none`;
- places percentage-width floated block boxes at the requested side;
- removes floated blocks from normal vertical flow;
- excludes active float rectangles from line boxes in following descendant paragraphs;
- restores full line width below the float;
- contains floats at the end of their containing block as a pragmatic EPUB layout rule.

The implementation does not yet support `clear`, restartable Story layout floats, or full browser-grade float stacking. Hardcopy's EPUB path uses ordinary `fz_layout_document`, not Story restart layout.

## Widow and orphan balancing patch

`patches/0002-html-widow-orphan-balance.patch` makes ordinary EPUB flow honor a
two-line paragraph boundary during automatic pagination:

- a paragraph that begins in the final line slot moves to the following page;
- a closing line that would occupy a page alone receives one or two preceding
  lines from the same flow;
- explicit page breaks retain their existing behavior;
- restartable Story layout retains its existing placement rules.

## Standalone image patches

`patches/0003-html-standalone-image-pages.patch`: an image with no text beside it up to its containing block becomes a plate that fills the content box on its own page; floated images and images with surrounding text stay inline at their intrinsic size.

`patches/0004-html-small-standalone-images.patch`: a standalone image narrower than 45% and lower than 35% of the content box (logo, ornament, icon) keeps its size in the text flow (`page_plate`, decided at layout).

## EPUB 3 navigation patch

`patches/0005-epub-nav-toc.patch` (recorded 2026-11-03; the change itself dates from 2026-09-14 and was already in `mupdf-src`): when the package has no NCX, the outline comes from the manifest item with the `nav` property (the `nav` with `epub:type` toc, else the first `nav`; nested `ol`/`li`/`a`).

## Rebuild

Run `python3 scripts/setup_deps.py` from the repository root. Build the
patched sources using `bash scripts/build_mupdf.sh --target linux-x86_64`,
`bash scripts/build_mupdf.sh --target android-arm64-v8a` or
`scripts/build_mupdf.ps1` for MinGW-w64.
