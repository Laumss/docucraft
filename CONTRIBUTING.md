# Contributing to DocuCraft

Thank you for your interest in contributing to **DocuCraft**! Whether you are reporting a layout bug, sharing a scanned-PDF preset, testing a Wi-Fi printer, or submitting C++ / Kotlin / TypeScript code, this guide explains where everything goes and how to get changes merged smoothly.

*(中文贡献指南见下方 [中文部分](#中文贡献指南)。)*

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
  - CJK vertical layout, fallback font slots, or PDF OCR questions.
- **Show and tell**:
  - **Custom Presets**: Share your favorite Reflow typography settings or Scanned-PDF rescue recipes (*Clarity / Clean / Weight / Ink / Image Contrast*) for Nomad or Manta.
  - **Font Pairings & Backgrounds**: Great e-ink TTF/OTF/TTC font combinations, custom paper textures, and borderless planner templates.
  - **Tested Printers**: Confirm printer models that work great with DocuCraft's direct LAN printing.
- **Ideas**: Early-stage feature brainstorming and UX exploration before turning them into actionable Issues or PRs.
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

---

<a id="中文贡献指南"></a>

## 中文贡献指南

欢迎参与 **DocuCraft** 开源社区贡献！无论是反馈排版/打印 Bug、分享扫描 PDF 增强预设与字体搭配、汇报打印机兼容性，还是提交代码改进，都可以参考以下说明。

### 1. 去哪里发帖？（Issues / Discussions / Pull Requests 分工）

- **[Discussions（讨论区）](https://github.com/Laumss/docucraft/discussions)**：安装与 `.snplg` 侧载答疑、Wi-Fi 局域网打印排障、字体与预设推荐、晒出你的排版方案或无白边模板、早期功能脑暴。
- **[Issues（问题追踪）](https://github.com/Laumss/docucraft/issues)**：可稳定复现的崩溃/排版缺陷/OCR 异常，以及边界清晰的具体功能建议。
- **[Pull Requests（代码合并）](https://github.com/Laumss/docucraft/pulls)**：基于 `release` 分支提交的 Bug 修复、性能优化、UI 改进、测试补充与文档更新。

### 2. Discussions 讨论区可以放什么？

- **Announcements（公告）**：版本发布说明与重要维护通知。
- **Q&A（问答互助）**：插件安装、IPP 打印机连不上/双面异常、Notipal 双语翻译联动、PC 协同（UDP/TCP `53421` / `43421`）、竖排与三槽回退字体配置等使用问题（解决后可标记采纳答案）。
- **Show and tell（晒单与分享）**：
  - **排版与扫描预设参数**：分享你在 Nomad / Manta 上调出的舒适流式字号边距，或发灰扫描件的「清晰度 / 背景净化 / 加粗 / 墨色浓淡 / 插图对比度」参数组合与前后对比图；
  - **字体搭配与无白边模板**：好用的墨水屏主字体 + 回退字体组合、自定义纸张背景图、自制满版手账/网格模板；
  - **打印机兼容清单**：实测局域网直打好用的打印机品牌与型号。
- **Ideas（新点子）**：还不确定具体实现细节的新玩法、交互改进讨论。
- **Polls / General（投票与综合交流）**：围绕墨水屏阅读、排版与 Supernote 工作流的自由讨论。

### 3. 如何提一个高质量 Issue？

1. **写明设备与版本**：注明机型（`Manta A5 X2`、`Nomad A6 X2`、`A5 X`、`A6 X` 或桌面端系统）、Chauvet 系统版本以及 DocuCraft 版本号（如 `v1.0.239`）。
2. **附带最小复现样章（非常关键）**：
   - 排版、双栏切分、漫画拆合页或 OCR 问题，若能附上 **截取出的 1–2 页问题样章**，定位速度会快非常多。
   - **请勿上传受版权保护的完整电子书**；同时**切勿上传** `%LOCALAPPDATA%\DocuCraft\gui_settings.json`（内含桌面端配对令牌）。
3. **打印问题请附打印机型号**：注明品牌型号、快速/600 DPI 高清模式、双面/拼版设置及界面提示信息。

### 4. 如何提交 Pull Request？

1. **目标分支**：请基于 **`release`** 分支创建开发分支并向 **`release`** 发起 PR，每个 PR 聚焦单一主题。
2. **编译与环境**：按 [README.md](README.md#building-from-source) 执行 `scripts/setup_deps.py` 与 MuPDF 构建脚本。
3. **代码规范**：
   - `core/` 必须保持纯平台无关 C++17（禁止在 `core/` 内引入 JNI、Android 或 `<windows.h>` 头文件）；
   - `PluginConfig.json` 保持插件身份字段不变，且不保留个人 `author` 字段（由社区共同维护）；
   - 所有文件统一采用 **无 BOM 的 UTF-8** 与 **LF** 换行符；TypeScript 禁止使用显式 `any`，禁止空 `catch` 吞异常；
   - 若升级或新增第三方依赖，需同步更新 [NOTICE](NOTICE) 并通过 `python3 scripts/test_release_docs.py`。
4. **本地验证**：提交前请运行对应模块的自动化测试（`ctest --preset linux-tests`、`:app:testDebugUnitTest`、`npm run typecheck && npm test` 等），UI 或渲染改动欢迎在 PR 中附上前后对比图。
5. **开源协议**：提交 PR 即表示你同意所贡献的代码按本仓库 [GNU AGPL-3.0-or-later](LICENSE) 协议开源发布。
