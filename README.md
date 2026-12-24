# DocuCraft

A fast document typesetting, PDF enhancement, page grid, and direct LAN printing plugin for Supernote — plus Linux/Windows CLI tools and a Windows desktop companion GUI.

![DocuCraft overview and Direct LAN Print](https://raw.githubusercontent.com/Laumss/docucraft/assets/docucraft-row1-slides-1-2-en.webp)
![Book Reflow and PDF Studio](https://raw.githubusercontent.com/Laumss/docucraft/assets/docucraft-row2-slides-3-4-en.webp)
![Manga Craft, Page Grid, Bilingual and Editable Color Markups](https://raw.githubusercontent.com/Laumss/docucraft/assets/docucraft-row3-slides-5-6-en.webp)

## Why DocuCraft?

Supernote is great to write on, which makes its reading and printing quirks even harder to ignore. Tweak an EPUB and the layout breaks. Darken a faint scanned PDF and the diagrams turn into solid black blobs. Double-page manga spreads are unreadable on a Nomad and weirdly giant on a Manta. Image templates leave stubborn white bars along the edges, and printing a note still means juggling files on a computer.

DocuCraft rebuilds the core engine from the ground up. Conversion runs 10x+ faster across every format, and the cleaner panel adds live page and chapter previews, real typeface rendering inside the font picker, and experimental batch conversion. You can sort out these everyday annoyances right on the tablet.

### 1. Ebooks & Documents That Actually Fit Your Eyes (EPUB, MOBI, AZW3, DOCX, TXT, Markdown)

You don't have to settle for rigid native EPUB layouts or plain text files. Adjust font size, stroke weight, line spacing, margins, custom paper backgrounds, or subtle dotted/dashed writing lines, and watch your actual chapter update live instead of converting blind. When you pick a custom TTF, OTF, or TTC font, each one renders in its real typeface right inside the picker, backed by three fallback slots so rare characters don't turn into empty boxes.

- Use **Compact**, **Book**, or **Relaxed** presets for novels, enable **Note Mode** to leave a wide side margin for handwritten notes, try **Vertical** mode for traditional right-to-left CJK books with rotated punctuation, combine two pages onto a **Book Spread** with adjustable center gap, save up to 10 personal custom presets (5 Reflow + 5 PDF), or pair with Notipal to generate side-by-side and stacked bilingual books.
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
