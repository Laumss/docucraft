#!/usr/bin/env bash
# Set JOBS to tune parallelism or REBUILD_MUPDF=1 to run make on a cache hit.
set -euo pipefail
if [[ $# != 2 || $1 != --target || ( $2 != linux-x86_64 && $2 != android-arm64-v8a ) ]]; then
    echo "Usage: $0 --target linux-x86_64|android-arm64-v8a" >&2
    exit 2
fi
cd "$(dirname "${BASH_SOURCE[0]}")/../third_party"
abi="${2#android-}"
lib="mupdf-prebuilt/lib/$abi"
out="build/$2"
if [[ ${REBUILD_MUPDF:-0} != 1 && -s "$lib/libmupdf.a" && -s "$lib/libmupdf-third.a" &&
      -s mupdf-prebuilt/include/mupdf/fitz.h && -s mupdf-prebuilt/harfbuzz/src/hb.h ]]; then
    echo "Using cached MuPDF for $2"
    exit 0
fi
if [[ ! -s mupdf-src/Makefile ]]; then
    echo "Run python3 scripts/setup_deps.py first." >&2
    exit 1
fi

flags=()
if [[ $abi == arm64-v8a ]]; then
    ndk="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-${ANDROID_NDK:-}}}"
    sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
    if [[ -z "$ndk" ]]; then
        ndk=$(find "$sdk/ndk" "$HOME" -mindepth 1 -maxdepth 1 -type d \
            \( -name 'android-ndk-r*' -o -path "$sdk/ndk/*" \) -print 2>/dev/null | sort -V | tail -1 || true)
    fi
    bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
    if [[ ! -x "$bin/aarch64-linux-android21-clang" ]]; then
        echo "Set ANDROID_NDK_HOME to an installed Linux Android NDK." >&2
        exit 1
    fi
    export PATH="$bin:$PATH"
    flags=(OS=android HAVE_OBJCOPY=no NEONFLAGS= "XCFLAGS=-fPIC -Wno-error"
           CC=aarch64-linux-android21-clang CXX=aarch64-linux-android21-clang++
           LD=aarch64-linux-android21-clang AR=llvm-ar RANLIB=llvm-ranlib)
fi

make -C mupdf-src -j"${JOBS:-4}" build=release "OUT=$out" HAVE_X11=no HAVE_GLUT=no \
    USE_TESSERACT=no HAVE_LIBCRYPTO=no "${flags[@]}" libs
mkdir -p "$lib" mupdf-prebuilt/harfbuzz/src
cp -R mupdf-src/include mupdf-prebuilt/
cp mupdf-src/thirdparty/harfbuzz/src/*.h mupdf-prebuilt/harfbuzz/src/
cp "mupdf-src/$out"/{libmupdf.a,libmupdf-third.a} "$lib/"
