# Contributing to DocuCraft

Thank you for your interest in contributing to **DocuCraft**! Whether you are reporting a layout bug, sharing a scanned-PDF preset, testing a Wi-Fi printer, or submitting C++ / Kotlin / TypeScript code, this guide explains where everything goes and how to get changes merged smoothly.

---

## 1. Where Should I Post? (Issues vs. Discussions vs. Pull Requests)

| Channel | When to Use It |
| :--- | :--- |
| **[GitHub Discussions](https://github.com/Laumss/docucraft/discussions)** | Installation & `.snplg` sideloading help, Wi-Fi printer troubleshooting, font/preset recommendations, sharing setups, and brainstorming rough ideas. |
| **[GitHub Issues](https://github.com/Laumss/docucraft/issues)** | Reproducible bugs, crashes, rendering/OCR defects, and concrete, well-scoped feature proposals. |
| **[Pull Requests](https://github.com/Laumss/docucraft/pulls)** | Code fixes, performance improvements, UI refinements, test coverage, and documentation updates targeting the `release` branch. |

---

## 2. What Belongs in Discussions?

Our [Discussions board](https://github.com/Laumss/docucraft/discussions) is organized into six categories:

- **Announcements**: Release highlights and important project updates from maintainers.
- **Q&A** *(Markable as Answered)*:
  - Sideloading `.snplg` packages or building from source.
  - Direct Wi-Fi (IPP) printer discovery, duplex, or paper-size questions.
  - Pairing with **Notipal** for bilingual book translation or setting up **PC Companion** over UDP/TCP `53421` (`43421` fallback).
  - CJK vertical layout, fallback font slots, localization, or PDF OCR questions.
- **Show and tell**:
  - **Custom Presets**: Share your favorite Reflow typography settings or Scanned-PDF rescue recipes (*Clarity / Clean / Weight / Ink / Image Contrast*) for Nomad or Manta.
  - **Font Pairings & Backgrounds**: Great e-ink TTF/OTF/TTC font combinations, custom paper textures, and borderless planner templates.
  - **Tested Printers**: Confirm printer models that work well with DocuCraft's direct LAN printing.
- **Ideas**: Early-stage feature brainstorming, multilingual/typography ideas, and UX exploration before turning them into actionable Issues or PRs.
- **Polls**: Community votes on default presets and roadmap priorities.
- **General**: Everything else related to Supernote reading, typesetting, and e-ink workflows.

---

## 3. How to Report a Good Issue

Use the [Bug Report](.github/ISSUE_TEMPLATE/bug_report.yml) or [Feature Request](.github/ISSUE_TEMPLATE/feature_request.yml) form when opening an issue:

1. **Specify Device & Versions**: Note your tablet (`Manta A5 X2`, `Nomad A6 X2`, `A5 X`, `A6 X`) or desktop OS, Supernote Chauvet OS version, and the exact DocuCraft version (e.g. `v1.0.239`).
2. **Attach a Minimal Sample Document (When Applicable)**:
   - Layout, scan-cleanup, comic-split, and OCR bugs are much faster to fix with a **1–2 page excerpt** that reproduces the issue.
   - **Do not upload full copyrighted books.** Trim the PDF to the single affected page or construct a small synthetic EPUB/DOCX/MD file.
3. **Include Printer Details for LAN Print Bugs**: Share the exact printer brand/model, whether you used Fast or 600 DPI mode, color mapping, duplex, and any IPP status message shown on screen.
4. **Protect Your Secrets**: Never share `%LOCALAPPDATA%\DocuCraft\gui_settings.json` — it contains your local PC Companion pairing tokens.

---

## 4. How to Submit a Pull Request

### Repository Layout

- `core/` — Platform-neutral C++17 engine (MuPDF integration, text/vertical/bilingual layout, scanned-PDF processor, PP-OCRv5 on ncnn, comic pipeline, PWG/print layout, streaming PDF writer).
- `cli/` — Cross-platform `docucraft-cli` binary (Linux & Windows).
- `gui/` — Windows Dear ImGui desktop application and LocalSend-compatible PC Companion server.
- `android/` — Supernote Android plugin (`me.laumss.docucraft`), JNI bridge, e-ink UI panels, IPP print client, and `.snplg` Gradle packaging tasks.
- `src/` — React Native / TypeScript plugin entry point and native module bridge.
- `tests/` & `gui/tests/` — C++ unit tests, Python CLI contract tests, PDF regression checks, and GUI/Companion tests.

### Development & Code Standards

1. **Base Branch**: Branch from and open Pull Requests against **`release`**.
2. **Build Setup**: Follow the exact commands in [README.md — Building from Source](README.md#building-from-source) to fetch pinned dependencies (`scripts/setup_deps.py`) and build patched MuPDF.
3. **Architecture Boundaries**:
   - Keep `core/` strictly platform-neutral C++17 — **no** JNI, Android, or Windows (`<windows.h>`) headers inside `core/`.
   - Preserve Supernote plugin identity fields in `PluginConfig.json` (`pluginID`, `pluginKey`, `name`, `jsMainPath`, `nativeCodePackage`, `reactPackages`). Do not re-add a personal `author` field in `PluginConfig.json`; DocuCraft is community-maintained.
   - Use **UTF-8 without BOM** and **LF** (`\n`) line endings across all files.
   - Avoid empty `catch` blocks, and do not introduce explicit `any` in TypeScript.
4. **Third-Party Dependencies & Attribution**:
   - Any change to third-party libraries, versions, or patches in `scripts/deps.lock.json`, `package.json`, `android/app/build.gradle`, or `third_party/` **must** update [NOTICE](NOTICE) and pass `python3 scripts/test_release_docs.py`.
5. **Run Verification Before Opening a PR**:
   ```bash
   # Release docs, setup script & plugin validator gates
   python3 scripts/test_release_docs.py
   python3 scripts/test_setup_deps.py
   python3 scripts/test_check_plugin.py

   # TypeScript & Jest
   npm run typecheck
   npm test

   # C++ core & CLI tests (Linux)
   ctest --preset linux-tests --output-on-failure

   # Android unit tests
   bash android/gradlew -p android :app:testDebugUnitTest
   ```
6. **License**: By submitting a Pull Request, you agree that your contribution is licensed under [GNU AGPL-3.0-or-later](LICENSE).
