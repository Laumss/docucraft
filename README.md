# DocuCraft

A fast document typesetting, PDF enhancement, page grid, and direct LAN printing plugin for Supernote — plus Linux/Windows CLI tools and a Windows desktop companion GUI.

![DocuCraft overview and Direct LAN Print](https://raw.githubusercontent.com/Laumss/docucraft/assets/docucraft-row1-slides-1-2-en.webp)
![Book Reflow and PDF Studio](https://raw.githubusercontent.com/Laumss/docucraft/assets/docucraft-row2-slides-3-4-en.webp)
![Manga Craft, Page Grid, Bilingual and Editable Color Markups](https://raw.githubusercontent.com/Laumss/docucraft/assets/docucraft-row3-slides-5-6-en.webp)

## Using DocuCraft on other E Ink devices

Two experimental versions are available from source. The Supernote features described below apply to the Supernote plugin.

- **[Standalone Android app](android/standalone)**. Choose this version to save a new PDF or CBZ. It shares the Supernote conversion panel, preview and presets. Use the system picker to open a document or up to 30 images, then choose where to save the result. It works offline and does not include OCR, bilingual output, printing or Supernote handwriting tools. See [Build the standalone APK](#build-the-standalone-apk).
- **[KOReader plugin](koreader/docucraft.koplugin)**. Choose this version to adjust the book you are reading. Copy the entire `docucraft.koplugin` folder into KOReader’s `plugins` directory and restart KOReader. Open a PDF and go to **Tools → DocuCraft · PDF 优化** for documents or **Tools → DocuCraft · 漫画** for comics. CBZ and CBR books opened with MuPDF use the comics entry. The controls are currently in Chinese. Adjust cropping, facing pages and reading direction per book. KOReader renders the original pages and handles dithering. The plugin does not rewrite the file.

### Help test on more E Ink devices

As the main maintainer, I have limited access to different E Ink readers. The initial device tests used a Supernote Nomad. If you have another reader, please [share a device report](https://github.com/Laumss/docucraft/issues) or [contribute a fix](CONTRIBUTING.md). Include the model, firmware, Android or KOReader version, file type, steps and what you saw. Screenshots or short logs with private information removed are especially helpful for refresh delays, file picker issues and pages that crop incorrectly.

## Why DocuCraft?

Supernote is great to write on, which makes its reading and printing quirks even harder to ignore. Tweak an EPUB and the layout breaks. Darken a faint scanned PDF and the diagrams turn into solid black blobs. Double-page manga spreads are unreadable on a Nomad and weirdly giant on a Manta. Image templates leave stubborn white bars along the edges, and printing a note still means juggling files on a computer.

DocuCraft rebuilds the core engine from the ground up. Conversion runs 10x+ faster across every format, and the cleaner panel adds live page and chapter previews, real typeface rendering inside the font picker, and experimental batch conversion. You can sort out these everyday annoyances right on the tablet.

### 1. Ebooks & Documents That Actually Fit Your Eyes (EPUB, MOBI, AZW3, DOCX, TXT, Markdown)

You don't have to settle for rigid native EPUB layouts or plain text files. Adjust font size, stroke weight, line spacing, margins, custom paper backgrounds, or subtle dotted/dashed writing lines, and watch your actual chapter update live instead of converting blind. When you pick a custom TTF, OTF, or TTC font, each one renders in its real typeface right inside the picker, backed by three fallback slots so rare characters don't turn into empty boxes.

- Use **Compact**, **Book**, or **Relaxed** presets for novels, enable **Note Mode** to leave a wide side margin for handwritten notes, try **Vertical** mode for traditional right-to-left CJK books with rotated punctuation, combine two pages onto a **Book Spread** with adjustable center gap or narrowed leaf width, save up to 10 personal custom presets (5 Reflow + 5 PDF), or pair with Notipal to generate side-by-side and stacked bilingual books.
- Markdown documents also support column-aligned tables (with repeated headers across page breaks) and deterministic grayscale rendering for supported Mermaid bar charts and vertical flowcharts.
- Pages render to your screen's exact resolution (no upscaling blur) while keeping a hidden text layer intact for search and selection.

### 2. Rescue Faint Scans & Cramped Two-Column PDFs

- On grey or shadowed scans with dark diagrams, cranking up contrast usually crushes illustrations into solid black. DocuCraft splits **clarity**, **background cleanup**, **stroke weight**, **ink darkness**, **background shading**, and **image contrast** into independent controls, so prose stays crisp while charts and photos remain intact.
- For dense two-column academic papers on a small screen, **Paper Columns**, **Compact** pages, and smart cropping strip wasted headers, footers, and white margins, turn two columns into a smooth single-column flow, stitch two pages onto one landscape sheet, and handle landscape PDF layouts cleanly.
- Need real font resizing on a fixed PDF? Built-in **PDF OCR** and text reflow pull text, formulas, lists, and tables into any preset, and text selection, underlining, and highlights stay aligned after reflow.

### 3. Manga That Feels Right on Both Nomad and Manta

- Supports EPUB, CBZ, PDF, MOBI, AZW3, and ZIP comics. Crop and split tiny double-page spreads into a natural pocket-book view, or merge two pages onto one landscape spread.
- On a big screen like Manta, full-bleed panels can feel a bit in your face. Add comfortable 4-side white margins so you don't have to hold the tablet at arm's length.
- Turn on simulated Japanese right-to-left page turning, soften harsh heavy inks with Bayer or Floyd-Steinberg 256-level grayscale dithering, and automatically drop redundant blank pages.

### 4. Truly Borderless Note Templates from Your Own Images

If you've ever set a planner or dot-grid image as a Supernote template and ended up with distracting white bars along the edges, this fixes it. Pick multiple images and stitch them into a borderless, full-bleed PDF template matched precisely to your screen (`1440×1920`, `1920×2560`, or `2400×3200`) with no extra white edges.

### 5. Print Notes & Documents Straight Over Wi-Fi (Linked Pages Included)

Connect directly to printers on your local network (driverless IPP/PWG, up to 600 DPI) without exporting through a phone or PC. Choose fast mode or 600 DPI HD printing, single / 2-up / 4-up imposition, duplex, multi-file queueing, and color ink remapping. If your note links out to external document or note pages, DocuCraft automatically pulls those referenced pages into the print queue for you.

### 6. Export Handwritten Markups as Real, Editable Color PDF Annotations & Side-Slide Page Grid

When you need to hand an annotated PDF to a colleague or keep editing on a laptop, export your Supernote strokes and highlights as standard PDF annotation objects you can select, move, or delete on a computer. You can also map black and grey strokes into classic fountain pen shades like Prussian Blue, Crimson, or Walnut Brown, with accurate layer alignment across devices. Enable page-image caching in plugin settings to unlock the 4 / 9 / 16 page-grid navigator for quick jumping.

> Open **DocuCraft** from both the Note and Document apps: document conversion is available in both; note printing lives in the Note app; document printing and editable annotation export live in the Document app. PC Companion is off by default and can be enabled in plugin settings.

---

## Supernote conversion settings

By default, tapping a document opens its preview. Turn on **Select multiple documents for conversion** in DocuCraft Settings to confirm a batch before previewing it. Image selection still supports multiple files, and bilingual conversion takes one document at a time.

**Save to** lets you choose the source folder (default) or the EXPORT folder. **File name** offers `Date_Name` (default), `Name` and `Name_Date`. Dates use YYYYMMDD, and duplicate names receive a number.

## Reading Scenarios & Recommended Workflows

DocuCraft gives you manual, predictable controls rather than opaque auto-magic. The guide below maps everyday EPUB / MOBI / AZW3 and PDF materials to the right mode, parameters, and preview checks.

### Choosing the Right Module

| Module | What It Controls | When & How to Use It |
| :--- | :--- | :--- |
| **Reflow** | Rebuilds text flow for your target screen — font family, size, line/paragraph spacing, first-line indent, and margins. | Best for prose ebooks and PDFs where you genuinely need larger type. Reflow repaginates the book. |
| **Reading Layouts** | **Compact**, **Book**, **Relaxed**, **Note**, **Vertical** (traditional CJK), and **Book Spread** (two-page view). | Start with **Book** for general reading; **Compact** for short-paragraph web fiction; **Note** for active margin writing; **Vertical** or **Book Spread** by habit and screen size. |
| **PDF Original** | Preserves original glyphs and vector figures; offers **Paper Columns** (2-column to 1-column flow), **Two-up**, and **Compact** auto-cropping. | Preferred for equations, diagrams, complex tables, and citation-sensitive PDFs. Cropping, splitting, or 2-up changes page numbering relative to the source file. |
| **Clarity & Image Tone** | Separate sliders for **Stroke weight**, **Ink darkness**, **Clarity**, **Clean background**, paper shading, and **Illustration contrast**. | Fix thin strokes, faded ink, grey scan paper, and crushed dark illustrations independently instead of cranking a single global contrast knob. |
| **OCR & Text Layer** | Recognizes missing text on image-only PDF pages (and feeds **Reflow** when resizing scanned prose). | Enable **OCR** when text selection is missing; pair **OCR + Ignore source text layer** when replacing a garbled legacy OCR layer. Spot-check names and numbers. |
| **Note Margin** | Reserves a dedicated handwriting zone (`25%`, `33%`, `42%`, or `50%` width/height) with adjustable gap and dotted/dashed guide lines. | Start at `25%` or `33%` for brief commentary; move to `42%` or `50%` for derivations and argument outlines. On fixed-layout PDFs, widen outer margins instead. |
| **Navigation & Grid** | **Bookmarks** (TOC), **Footer progress**, and the **Page Grid** thumbnail navigator (`4 / 9 / 16` cells). | Keep **Bookmarks** on for long books and omnibuses. Turn on **Save page images** in settings before converting if you want visual Page Grid jumping. |
| **Bilingual (with Notipal)** | Pairs original paragraphs with translations from **Notipal** in stacked or side-by-side layout for selected chapters or PDF page ranges. | Preview and convert a single chapter or short page range first to verify terminology and paragraph pairing before running a whole book. |
| **Editable PDF Markups** | Exports Supernote handwriting, highlights, and underlines as movable standard PDF annotations with optional ink-color mapping. | Annotate your generated reading PDF in the native Supernote reader, then export when moving to a desktop PDF editor. |
| **Live Preview & Presets** | Previews actual pages, chapters, and real font faces before conversion; stores 10 custom presets (5 Reflow + 5 PDF) plus experimental batch mode. | Dial in one representative book first and save a preset. Test experimental batch conversion on a small group before converting a library. |

### Ebook Scenarios (EPUB, MOBI, AZW3)

| Reading Material | Recommended Starting Point | What to Preview & Check |
| :--- | :--- | :--- |
| **1. Everyday Prose Novels** | `Reflow` → **Book**; set typeface, font size, and line spacing first, then paragraph spacing and margins on a clean white page. | Check one body page and one chapter-opening page for clear heading hierarchy, then save as your daily novel preset. |
| **2. Light Novels (Art & Ruby)** | `Reflow` → **Book** (or **Vertical** for Japanese editions); tune text weight and **Illustration contrast** separately. | Preview prose, full-page grayscale art, paragraphs around illustrations, and ruby/furigana lines before converting. |
| **3. Downloaded Long-Form Fic (e.g. AO3)** | `Reflow` → **Book** with `0` first-line indent for English left-aligned prose; keep moderate paragraph spacing. | Check author notes, italics, and scene-break dividers. When an ongoing work updates, save to a new filename so older handwritten notes stay aligned with the old PDF. |
| **4. Long Web Serials (1,000+ Chapters)** | Compare **Compact** vs. **Book** to tame short-paragraph page bloat; enable **Bookmarks** and **Footer progress**. | Spot-check early, middle, and late chapters. Convert per volume if the source is already split into volumes. |
| **5. Classic Tomes with Heavy Footnotes** | **Book** + **Bookmarks**; enable **Note** (`25%` or `33%`) if tracking large character casts or chapter summaries. | Preview a footnote-heavy page — recognized EPUB footnotes are placed near their citing paragraphs rather than hidden behind pop-ups. |
| **6. Omnibuses & Multi-Volume Box Sets** | Verify the multi-level (`Work → Volume → Chapter`) TOC in preview first; enable **Bookmarks** (and **Save page images** for Page Grid). | Try **Book Spread** on Manta if you want an open-book feel, or stick to single-page if type gets too small. |
| **7. Short Story & Essay Collections** | **Book** with clear section spacing and **Bookmarks** for non-linear, story-by-story jumping. | Check the opening story, a mid-book piece, epigraphs, and story boundaries so pieces don't visually run together. |
| **8. Poetry, Drama & Line-Sensitive Verse** | **Book** or **Relaxed** with `0` first-line indent; avoid compressing paragraph/stanza gaps. | Preview the longest verse lines, speaker turns, and stage directions so intentional line breaks and whitespace stay legible. |
| **9. Foreign Originals & Bilingual Study** | `Reflow` for monolingual reading; **Bilingual** (paired with **Notipal**) for paragraph-paired study editions. | Use stacked layout on Nomad or side-by-side landscape on Manta; test 1 chapter first to verify paragraph pairing. |
| **10. Philosophy, History & Monographs** | `Reflow` + **Note** (`25%–33%` for brief glosses, `42%–50%` for structured argument maps) + dotted/dashed writing guides. | Balance margin ratio against body font size and total page count, then write and highlight in the stock Supernote reader. |
| **11. Classical Literature & Vertical CJK** | **Vertical** mode with high-coverage CJK fallback fonts; optionally apply Simplified/Traditional script conversion in export options. | Check proper nouns, rare glyphs, brackets, dashes, and inline numbers. Keep original script untouched for textual criticism. |
| **12. Technical EPUBs (Code, Tables, Lists)** | **Book** with generous line width; inspect Serif, Sans, and Mono font slots in the font dialog. | Preview the longest code block, widest table, and nested lists. If complex wide tables still wrap poorly, use the book's PDF edition in **Original** mode instead. |

### PDF Scenarios

| PDF Material / Symptom | Recommended Starting Point | What to Preview & Check |
| :--- | :--- | :--- |
| **13. Single-Column Prose PDFs with Tiny Type** | `Reflow` → **Book** using the existing text layer (no OCR needed when selectable text is clean). | Check paragraph joins, hyphenation, and whether running headers/footers leak into body text. Keep the source PDF handy for original page citations. |
| **14. Two-Column Academic Papers & Journals** | `Original` → **Paper Columns** to linearize columns while preserving exact vector math and font glyphs. | Preview the abstract, 2-column body, full-width figures, cross-column tables, footnotes, and bibliography order. |
| **15. Clean Image-Only Scanned PDFs** | `Original` + **OCR** to keep page layout while adding selectable text, or `Reflow` + **OCR** to resize type. | If the file has a broken old OCR layer, enable **OCR + Ignore source text layer** together, then test text selection on a few lines. |
| **16. Yellowed, Faint, or Spine-Shadowed Scans** | `Original` + step-by-step **Clean background**, **Clarity**, **Ink darkness**, **Stroke weight**, and **Illustration contrast**. | Compare your worst scan page against a normal page so dark illustrations and thin strokes aren't over-processed. |
| **17. Math, Physics & Engineering Textbooks** | `Original` single-page layout preserving native line spacing and figure-to-equation proximity; widen margins slightly for scratch work. | Preview multi-line equations, fine-line diagrams, and dense figure captions. Check pagination before forcing landscape output. |
| **18. Datasheets, Pinouts & Wide-Table Manuals** | `Original` following source orientation (or landscape); crop conservatively and enable **Save page images** for Page Grid lookup. | Inspect edge units, pin labels, subscripts, and fine table rules (avoid excessive stroke weight). Use **Two-up** only when side-by-side spreads remain sharp. |
| **19. Slide Decks & Lecture Handouts** | `Original` with 1-to-1 page correspondence — disable auto-trim, column splitting, and Two-up; keep native landscape orientation. | Check slide borders, bottom footnotes, and light-grey legend labels so every slide maps to exactly one output page. |
| **20. Legal Statutes, Standards & Reports** | `Original` single-page with `0` header/footer cut and no auto-trim or splitting so source page numbers stay intact for citation. | Annotate and highlight on Supernote, then export via **Editable PDF Annotations** for desktop review. |

### 5 Recommended Workflows

1. **Workflow A — Tune Once, Reuse Everywhere *(Novels, Light Novels & Fiction)***
   Open one representative EPUB in `Convert → Reflow → Book`, choose single-page or **Book Spread**, dial in font, size, line spacing, and margins, and preview a body page, a chapter opener, and an illustration or scene break. Save it as a personal preset, verify bookmarks and text selection in the Supernote reader, and reuse that preset across similar books.
2. **Workflow B — Long-Haul Editions *(Web Serials, Classics & Omnibuses)***
   Verify the source volume/chapter TOC in preview first, compare **Compact** vs. **Book** (adding a **Note** margin if needed), and spot-check early, middle, and footnote/illustration pages. Enable **Bookmarks** (plus **Footer progress** and **Save page images** if you want the Page Grid), then stick to that generated edition for long-term annotations.
3. **Workflow C — Symptom-Driven PDF Triage**
   Decide first whether you must resize type (`Reflow`) or preserve formulas, tables, and page correspondence (`Original`):
   - *Tiny single-column prose* → `Reflow` (existing text layer)
   - *Cramped 2-column paper* → `Original → Paper Columns`
   - *Image-only scan* → `Original` or `Reflow` + **OCR** (add **Ignore source text layer** if legacy OCR is garbled)
   - *Grey paper / spine shadow / faint ink* → `Original` + independent **Clean background**, **Clarity**, **Ink**, **Weight**, and **Illustration** sliders
   - *Textbooks, datasheets & slides* → `Original` single-page layout
4. **Workflow D — Close Reading, Handwriting & Editable Color Markup Export**
   Generate a reading edition with room to think (`Reflow → Note` for ebooks, or `Original` with wider margins for fixed PDFs). Write notes, underline, and highlight in the native Supernote reader, then open DocuCraft in the Document app to run **Editable PDF Annotations** with ink-color remapping for desktop PDF apps.
5. **Workflow E — Sample-First Bilingual Books *(with Notipal)***
   Ensure **Notipal** is installed and configured with a translation provider, switch DocuCraft to **Bilingual**, and pick your target language plus **one chapter** (or a few PDF pages). Test stacked layout on Nomad or side-by-side landscape on Manta, verify proper nouns and paragraph pairing, and expand the chapter/page range once satisfied.

---

## Building from Source

Prerequisites: Git, Python 3.12, CMake 3.22+, Ninja, and a C++17 GCC/MinGW toolchain. Use a short path without spaces. Run all commands from the repository root; the first build requires internet access.

```sh
git clone https://github.com/Laumss/docucraft.git
cd docucraft
```

`scripts/setup_deps.py` downloads and verifies dependencies pinned in [scripts/deps.lock.json](scripts/deps.lock.json), applies the [five MuPDF 1.24.10 patches](third_party/mupdf/PATCHES.md), and prepares ncnn and PP-OCRv5. MuPDF is required; the build scripts reuse existing static libraries. Rebuild from a clean checkout whenever toolchains or patches change.

### Linux x86_64 CLI

On Ubuntu, install `build-essential ninja-build zlib1g-dev fontconfig fonts-dejavu-core python3-venv`. The example below renders a single-page PDF:

```bash
python3 scripts/setup_deps.py --ocr-target linux-x86_64
bash scripts/build_mupdf.sh --target linux-x86_64
cmake --preset linux-cli
cmake --build --preset linux-cli -j4
printf 'DocuCraft\n' > build/demo.txt
./build/linux-cli/cli/docucraft-cli --input build/demo.txt --output build/demo.pdf --font-family "DejaVu Sans"
```

Run `--help` for all CLI flags (choose a font containing the required glyphs for CJK documents). When relocating the CLI binary, keep `third_party/ncnn/linux-x86_64/lib/libncnn.so.1` and system runtime libraries available (`ldd` to inspect).

The regression test suite uses a separate CMake preset producing `build/linux-tests/cli/docucraft-cli`:

```bash
python3 -m venv build/venv
. build/venv/bin/activate
python -m pip install -r tests/requirements.txt
cmake --preset linux-tests
cmake --build --preset linux-tests -j4
ctest --preset linux-tests --output-on-failure
```

### Windows x86_64 CLI & Dear ImGui GUI

Install the MinGW-w64 toolchain in an MSYS2 MINGW64 shell:

```bash
pacman -S --needed make bash coreutils mingw-w64-x86_64-gcc mingw-w64-x86_64-zlib mingw-w64-x86_64-ninja
```

Then in PowerShell 7 (with Windows Python, CMake, and Git installed; adjust `$msys` to match your MSYS2 path), `setup_deps.py` builds ncnn from source with MinGW-w64:

```powershell
$msys = "C:\msys64"
$env:PATH = "$msys\mingw64\bin;$msys\usr\bin;$env:PATH"
$env:CC = "gcc"
$env:CXX = "g++"
python -m pip install -r tests/requirements.txt
python scripts/setup_deps.py --ocr-target mingw-x86_64
./scripts/build_mupdf.ps1
cmake --preset windows-mingw-gui
cmake --build --preset windows-mingw-gui -j4
cmake --build --preset windows-mingw-gui -j4 --target gui_contracts gui_process_tests gui_companion_tests
./build/windows-mingw-gui/gui/tests/gui_contracts.exe
./build/windows-mingw-gui/gui/tests/gui_process_tests.exe
./build/windows-mingw-gui/gui/tests/gui_companion_tests.exe
python tests/cli_contract_test.py build/windows-mingw-gui/cli/docucraft-cli.exe
python tests/run_pdf_regression.py seams build/windows-mingw-gui/cli/docucraft-cli.exe
./build/windows-mingw-gui/gui/docucraft-gui.exe
```

The GUI invokes `docucraft-cli.exe` from its own directory or an adjacent `cli` folder. When distributing Windows binaries, bundle the required MinGW runtime DLLs. Companion pairing tokens are stored in `%LOCALAPPDATA%\DocuCraft\gui_settings.json` — do not share that file.

PC Companion uses UDP 53421 for discovery and TCP 53421 by default (falling back to TCP 43421 if Windows blocks or occupies 53421, displaying the active port in the UI).

### Build the standalone APK

The app requires Android 8.1 or later, an arm64-v8a device and a system file picker. Use the Android SDK, NDK, CMake and JDK versions in the Supernote build section below. The standalone build does not require OCR models.

```bash
python3 scripts/setup_deps.py --no-ocr
bash scripts/build_mupdf.sh --target android-arm64-v8a
bash android/gradlew -p android :standalone:testDebugUnitTest :standalone:assembleDebug
python3 scripts/check_standalone.py android/standalone/build/outputs/apk/debug/standalone-debug.apk
```

Install `android/standalone/build/outputs/apk/debug/standalone-debug.apk` on the reader. Its package ID is `me.laumss.docucraft.standalone`, so it can coexist with the Supernote plugin.

### Android arm64-v8a Supernote Plugin (`.snplg`)

On Linux x86_64 or WSL, install GNU Make, JDK 17, Node.js 22, and the Linux Android SDK Command-line Tools. Point `JAVA_HOME` and `ANDROID_HOME` at your installations, add `sdkmanager` to `PATH`, and accept SDK licenses. Minimum Android API is 27 on a compatible Supernote host.

```bash
sdkmanager 'platforms;android-35' 'build-tools;35.0.0' 'ndk;27.3.13750724' 'cmake;3.22.1'
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/27.3.13750724"
export DOCUCRAFT_REQUIRE_OCR=ON
npm ci
python3 scripts/setup_deps.py --ocr-target arm64-v8a
bash scripts/build_mupdf.sh --target android-arm64-v8a
bash android/gradlew -p android :app:testDebugUnitTest
./buildPlugin.sh --variant dev
./buildPlugin.sh --variant release --use-existing-bundle
python3 scripts/check_plugin.py build/outputs/DocuCraft-{dev,release}.snplg
```

- **Incremental builds**: keep the environment variables above and run `./buildPlugin.sh --variant dev` or `./buildPlugin.sh --variant release`. Add `--offline` once caches are warm. Omit `--use-existing-bundle` whenever JS/TS files change.
- **Outputs**: `build/outputs/DocuCraft-dev.snplg` and `build/outputs/DocuCraft-release.snplg`. `scripts/check_plugin.py` verifies metadata, the Metro JS bundle, a single `libdocucraft_jni.so`, and both PP-OCRv5 models. Plugin version is driven by [PluginConfig.json](PluginConfig.json).
- **Signing**: local and unsigned CI builds fall back to the debug keystore. For production release signing, set all four environment variables before running the release build: `DOCUCRAFT_KEYSTORE_PATH` (absolute path recommended), `DOCUCRAFT_KEYSTORE_PASSWORD`, `DOCUCRAFT_KEYSTORE_ALIAS`, and `DOCUCRAFT_KEYSTORE_KEY_PASSWORD`.

---

## Credits, Sample Documents & License

- **DocuCraft** is built on MuPDF (© Artifex Software, Inc.) and released under the [GNU AGPL-3.0-or-later](LICENSE) license.
- **Third-party notices**: see [NOTICE](NOTICE) for full third-party component attributions and licenses, and [.github/workflows/ci.yml](.github/workflows/ci.yml) for CI build definitions.
- **Bundled demo documents (CC BY 4.0)**:
  - `android/app/src/main/assets/sample_paper.pdf`: excerpt (pages 127–133) from *"Automatically Tagging Constructions of Causation and Their Slot-Fillers"* by Jesse Dunietz, Lori Levin, and Jaime Carbonell (TACL 2017, © Association for Computational Linguistics).
  - `android/app/src/main/assets/sample_comic.pdf`: four pages from *Pepper&Carrot* by David Revoy ([www.peppercarrot.com](https://www.peppercarrot.com/), CC BY 4.0).
- **Acknowledgements**: thanks to PrettyAct1381 (critical bug report), No_Ratio_2483 (detailed UI feedback), and 🌜WM🌛 (plugin icons and UI style inspiration).
- **AI Coding Contributors**: refactored and developed with assistance from [OpenAI Codex](https://github.com/oai-codex) and [Google Antigravity](https://github.com/google-antigravity).
