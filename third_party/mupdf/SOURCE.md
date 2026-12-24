# MuPDF SDK

DocuCraft links MuPDF 1.24.10 and its bundled HarfBuzz and libjpeg.
The source URL and SHA-256 checksums are in
[`scripts/deps.lock.json`](../../scripts/deps.lock.json). The five local
patches and their build instructions are listed in [PATCHES.md](PATCHES.md).

The SDK contains `include`, `harfbuzz/src`, and `lib/<abi>` under
`third_party/mupdf-prebuilt`. Each platform uses its own pair of static
archives, `libmupdf.a` and `libmupdf-third.a`.

| Target | ABI directory |
|---|---|
| Linux | linux-x86_64 |
| Windows MinGW-w64 | x86_64 |
| Android | arm64-v8a |
