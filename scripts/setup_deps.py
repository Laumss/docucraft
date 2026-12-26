#!/usr/bin/env python3
"""Prepare DocuCraft dependencies with Python 3.12+ and Git. See deps.lock.json."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import tempfile
import urllib.request
import zipfile

SCRIPT = Path(__file__).resolve()
TP = SCRIPT.parents[1] / "third_party"
DOWNLOADS = TP / "downloads"
LOCK = json.loads(SCRIPT.with_name("deps.lock.json").read_text(encoding="utf-8"))


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def verify(path, expected):
    if digest(path) != expected:
        raise ValueError(f"SHA-256 mismatch for {path}")


def download(url, expected):
    path = DOWNLOADS / url.rsplit("/", 1)[1]
    if not path.is_file() or digest(path) != expected:
        print(f"Downloading {url}", flush=True)
        with tempfile.TemporaryDirectory(dir=DOWNLOADS) as tmp:
            part = Path(tmp) / path.name
            with urllib.request.urlopen(url, timeout=120) as response, part.open("wb") as stream:
                shutil.copyfileobj(response, stream)
            verify(part, expected)
            part.replace(path)
    return path


def skip_cache(directory, names):
    return [name for name in names if name in (".git", "build") or (Path(directory) / name).is_symlink()]


def fill_missing(src, dest):
    # A local build may already have populated the libjpeg include directories.
    if Path(dest).exists():
        verify(Path(dest), digest(Path(src)))
    else:
        shutil.copy2(src, dest)


def install_mupdf(cache):
    config = LOCK["mupdf"]
    patches = TP / "mupdf/patches"
    if sorted(p.name for p in patches.glob("*.patch")) != sorted(config["patches"]):
        raise ValueError("Unexpected MuPDF patch set")
    for name, expected in config["patches"].items():
        verify(patches / name, expected)

    source = TP / "mupdf-src"
    with tempfile.TemporaryDirectory(dir=DOWNLOADS) as tmp:
        tree = source
        if not (source / "Makefile").is_file():
            if cache:
                print("Copying local MuPDF source without build outputs", flush=True)
                tree = Path(tmp) / "src"
                shutil.copytree(cache / "mupdf-src", tree, ignore=skip_cache)
            else:
                try:
                    archive = download(config["url"], config["sha256"])
                except OSError:
                    archive = download(config["mirror"], config["sha256"])
                with tarfile.open(archive) as tar:
                    tar.extractall(tmp, filter="data")
                tree = Path(tmp) / "mupdf-1.24.10-source"
            if not all(digest(tree / name) == sha for name, sha in config["patched"].items()):
                # Avoid treating a temporary tree as a subdirectory of the parent Git checkout.
                env = dict(os.environ, GIT_CEILING_DIRECTORIES=str(tree.parent))
                for name in sorted(config["patches"]):
                    subprocess.run(["git", "-c", "core.autocrlf=false", "-c", "core.eol=lf", "apply", patches / name], cwd=tree, env=env, check=True)
        version = (tree / "include/mupdf/fitz/version.h").read_text(encoding="utf-8")
        if '#define FZ_VERSION "1.24.10"' not in version or not (tree / "Makefile").is_file():
            raise ValueError(f"Expected a MuPDF 1.24.10 source tree at {tree}")
        for name, sha in config["patched"].items():
            verify(tree / name, sha)
        if tree != source and source.exists():
            shutil.copytree(tree, source, dirs_exist_ok=True, copy_function=fill_missing)
        elif tree != source:
            tree.rename(source)
    print("Verified MuPDF 1.24.10 and five patches")
    if cache:
        reuse_libraries(cache, config.get("local_libraries", {}))


def reuse_libraries(cache, libraries):
    sdk = TP / "mupdf-prebuilt"
    for abi, files in libraries.items():
        # The legacy x86_64 package is COFF. Linux ELF archives have their own path.
        src = cache / ("mupdf-src/build/linux-links" if abi == "linux-x86_64" else f"mupdf/lib/{abi}")
        dest = sdk / "lib" / abi
        if not dest.exists() and not src.is_dir():
            continue
        for name, sha in files.items():
            verify((dest if dest.exists() else src) / name, sha)
        if not dest.exists():
            dest.mkdir(parents=True)
            for name in files:
                shutil.copyfile(src / name, dest / name)
    if libraries:
        if not (sdk / "include").exists():
            shutil.copytree(TP / "mupdf-src/include", sdk / "include")
        if not (sdk / "harfbuzz").exists():
            (sdk / "harfbuzz/src").mkdir(parents=True)
            for header in (TP / "mupdf-src/thirdparty/harfbuzz/src").glob("*.h"):
                shutil.copyfile(header, sdk / "harfbuzz/src" / header.name)


def install_models(cache):
    config = LOCK["ppocr"]
    dest = TP / "ppocr"
    dest.mkdir(exist_ok=True)
    for rel, expected in config["files"].items():
        file = dest / Path(rel).name
        if file.is_file():
            verify(file, expected)
            continue
        if cache:
            src = cache / "ppocr" / file.name
            verify(src, expected)
        else:
            src = download(config["base"] + "/" + rel, expected)
        shutil.copyfile(src, file)


def build_mingw(src, dest, version):
    # Tencent distributes MSVC binaries only on Windows. Keep the C++ ABI consistent.
    build = src / "build"
    subprocess.run(["cmake", "-S", src, "-B", build, "-G", "Ninja", "-DCMAKE_BUILD_TYPE=Release",
                    "-DCMAKE_POLICY_VERSION_MINIMUM=3.5",
                    "-DCMAKE_C_COMPILER=gcc", "-DCMAKE_CXX_COMPILER=g++", f"-DCMAKE_INSTALL_PREFIX={dest}",
                    f"-DNCNN_VERSION={version}", "-DNCNN_VULKAN=OFF", "-DNCNN_SHARED_LIB=OFF",
                    "-DNCNN_BUILD_TOOLS=OFF", "-DNCNN_BUILD_EXAMPLES=OFF", "-DNCNN_BUILD_BENCHMARK=OFF"],
                   check=True)
    subprocess.run(["cmake", "--build", build, "--target", "install", "-j", os.getenv("JOBS", "4")], check=True)


def extract_ncnn(target, tmp, config):
    if target == "mingw-x86_64" and sys.platform != "win32":
        raise ValueError("Build the MinGW-w64 ncnn SDK on Windows")
    spec = config["archives"][target]
    archive = download(config["base"] + "/" + spec["file"], spec["sha256"])
    with zipfile.ZipFile(archive) as zip_file:
        zip_file.extractall(tmp)
    if target == "mingw-x86_64":
        build_mingw(tmp, tmp / "install", config["version"])
        return tmp / "install"
    root, = tmp.iterdir()
    if target == "arm64-v8a":
        return root / target
    # The upstream ZIP stores the SONAME as a symlink. ZipFile extracts its target as text.
    soname = root / "lib/libncnn.so.1"
    real, = soname.parent.glob("libncnn.so.1.*")
    real.replace(soname)
    return root


def install_ncnn(target, cache):
    config = LOCK["ncnn"]
    dest = TP / "ncnn" / target
    lib = "lib/libncnn.so.1" if target == "linux-x86_64" else "lib/libncnn.a"
    with tempfile.TemporaryDirectory(dir=DOWNLOADS) as tmp:
        src = dest
        if not dest.exists():
            src = cache / "ncnn" / target if cache else extract_ncnn(target, Path(tmp), config)
        platform = (src / "include/ncnn/platform.h").read_text(encoding="utf-8")
        if (f'#define NCNN_VERSION_NUMBER {config["version"]}' not in platform
                or not (src / "include/ncnn/net.h").is_file() or not (src / lib).is_file()):
            raise ValueError(f"Invalid ncnn SDK at {src}")
        if cache and target == "arm64-v8a":
            verify(src / lib, config["local_android_library"])
        if src != dest:
            shutil.copytree(src / "include", dest / "include", ignore=skip_cache)
            (dest / "lib").mkdir()
            shutil.copyfile(src / lib, dest / lib)
    print(f'Verified ncnn {config["version"]} for {target}')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reuse-local", type=Path, help="Offline import from a local third_party directory")
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--no-ocr", action="store_true", help="Skip downloading ncnn and PP-OCRv5")
    group.add_argument("--ocr-target", choices=LOCK["ncnn"]["archives"], help="Prepare only this ncnn SDK")
    args = parser.parse_args()
    cache = args.reuse_local
    DOWNLOADS.mkdir(exist_ok=True)
    install_mupdf(cache)
    if not args.no_ocr:
        if args.ocr_target:
            targets = [args.ocr_target]
        elif cache:
            targets = [abi for abi in LOCK["ncnn"]["archives"] if (cache / "ncnn" / abi).is_dir()]
            if not targets:
                raise ValueError("Local cache contains no supported ncnn SDK")
        else:
            targets = ["arm64-v8a", "mingw-x86_64" if sys.platform == "win32" else "linux-x86_64"]
        for target in targets:
            install_ncnn(target, cache)
        install_models(cache)
        print("Verified PP-OCRv5 mobile")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, tarfile.TarError, zipfile.BadZipFile, subprocess.CalledProcessError) as error:
        sys.exit(f"Dependency setup failed: {error}")
