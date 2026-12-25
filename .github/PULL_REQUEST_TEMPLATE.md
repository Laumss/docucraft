## Summary

Describe what this pull request changes and why.

## Related Issue or Discussion

Closes # / Relates to #

## Affected Areas

- [ ] `core/` — Platform-neutral C++17 typesetting, PDF, comic, OCR, or print engine
- [ ] `cli/` — Command-line interface (`docucraft-cli`)
- [ ] `gui/` — Windows Dear ImGui desktop app & PC Companion
- [ ] `android/` — Supernote Android host integration, native UI panels, or IPP printing
- [ ] `src/` — TypeScript / React Native plugin entry & bridge
- [ ] `scripts/` / `.github/` / Documentation

## Checklist

- [ ] Target branch is `release` and changes stay focused on a single concern.
- [ ] `core/` remains strictly platform-neutral C++17 (no JNI, Android, or Win32 headers in `core/`).
- [ ] All modified files use UTF-8 (no BOM) with LF line endings, and TypeScript code passes `npm run typecheck` without explicit `any`.
- [ ] Automated tests were added or updated, and relevant test suites pass locally:
  - C++ core/CLI: `ctest --preset linux-tests --output-on-failure`
  - Android unit tests: `bash android/gradlew -p android :app:testDebugUnitTest`
  - JS/TS & release gates: `npm run typecheck && npm test && python3 scripts/test_release_docs.py`
- [ ] If third-party dependencies, patches, or versions changed, `NOTICE` and `scripts/deps.lock.json` are updated accordingly.
- [ ] I confirm this contribution is submitted under the project's [GNU AGPL-3.0-or-later](LICENSE) license.

## Verification & Screenshots

Describe how you verified the change (test output, CLI command, or before/after screenshots on Nomad / Manta / Desktop).
