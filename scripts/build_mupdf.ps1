# Use a MinGW-w64 shell toolchain with GNU make, bash and coreutils on PATH.
param([int]$Jobs = 4)
$ErrorActionPreference = 'Stop'
$thirdParty = Join-Path $PSScriptRoot '../third_party'
$sdk = Join-Path $thirdParty 'mupdf-prebuilt'
$lib = Join-Path $sdk 'lib/x86_64'
$source = Join-Path $thirdParty 'mupdf-src'
if ($env:REBUILD_MUPDF -ne '1' -and
    (Test-Path "$lib/libmupdf.a") -and (Test-Path "$lib/libmupdf-third.a") -and
    (Test-Path "$sdk/include/mupdf/fitz.h") -and (Test-Path "$sdk/harfbuzz/src/hb.h")) {
    Write-Host 'Using cached MuPDF for MinGW-w64'
    exit 0
}
if (!(Test-Path "$source/Makefile")) { throw 'Run python scripts/setup_deps.py first.' }
$make = Get-Command make.exe, mingw32-make.exe -ErrorAction SilentlyContinue | Select-Object -First 1
if (!$make) { throw 'Install GNU make and MinGW-w64.' }
Push-Location $source
try {
    & $make.Source "-j$Jobs" build=release OS=MINGW OUT=build/mingw-x86_64 CC=gcc CXX=g++ `
        HAVE_OBJCOPY=no HAVE_X11=no HAVE_GLUT=no USE_TESSERACT=no HAVE_LIBCRYPTO=no `
        'XCFLAGS=-Wno-incompatible-pointer-types -Wno-int-conversion -Wno-implicit-function-declaration -Wno-error' libs
    if ($LASTEXITCODE -ne 0) { throw "MuPDF build failed ($LASTEXITCODE)" }
    New-Item -ItemType Directory -Force -Path $lib, "$sdk/harfbuzz/src", "$sdk/include" | Out-Null
    Copy-Item -Force -Recurse include/* "$sdk/include/"
    Copy-Item -Force thirdparty/harfbuzz/src/*.h "$sdk/harfbuzz/src/"
    Copy-Item -Force build/mingw-x86_64/libmupdf.a, build/mingw-x86_64/libmupdf-third.a $lib
} finally {
    Pop-Location
}
