"""Offline integration checks. Run with python3 scripts/test_setup_deps.py."""
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import tempfile
import unittest
import zipfile


def write(file, data):
    file.parent.mkdir(parents=True, exist_ok=True)
    file.write_bytes(data)
    return hashlib.sha256(data).hexdigest()


class Dependencies(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        scripts = self.root / "scripts"
        scripts.mkdir()
        for script in ("setup_deps.py", "build_mupdf.sh", "build_mupdf.ps1"):
            path = Path(__file__).with_name(script)
            self.assertTrue(path.is_file(), f"missing {script}")
            shutil.copy(path, scripts)
        self.tp = self.root / "third_party"
        self.src = self.tp / "mupdf-src"
        self.cache = self.root / "cache"
        source = self.cache / "mupdf-src"
        write(source / "include/mupdf/fitz/version.h", b'#define FZ_VERSION "1.24.10"\n')
        write(source / "include/mupdf/fitz.h", b"header")
        write(source / "thirdparty/harfbuzz/src/hb.h", b"hb")
        write(source / "Makefile", b'libs:\n\tmkdir -p $(OUT)\n\techo $(OS) > $(OUT)/libmupdf.a\n\techo third > $(OUT)/libmupdf-third.a\n')
        self.html = "source/html/html-layout.c"
        write(source / self.html, b"0\n")
        tar = self.cache / "source.tar.gz"
        with tarfile.open(tar, "w:gz") as archive:
            archive.add(source, "mupdf-1.24.10-source")
        patches = {}
        for index in range(5):
            name = f"{index}.patch"
            diff = f"--- a/{self.html}\n+++ b/{self.html}\n@@ -1 +1 @@\n-{index}\n+{index+1}\n"
            patches[name] = write(self.tp / "mupdf/patches" / name, diff.encode())
        self.lock = {
            "mupdf": {"url": tar.as_uri(), "sha256": hashlib.sha256(tar.read_bytes()).hexdigest(),
                      "patches": patches, "patched": {self.html: hashlib.sha256(b"5\n").hexdigest()}},
            "ppocr": {"base": self.cache.as_uri(), "files": {"assets/model": write(self.cache / "assets/model", b"model")}},
            "ncnn": {"base": self.cache.as_uri(), "version": "20261020", "archives": {}}
        }

    def setup_deps(self, *args, success=True):
        (self.root / "scripts/deps.lock.json").write_text(json.dumps(self.lock))
        result = subprocess.run([sys.executable, self.root / "scripts/setup_deps.py", *args],
                                capture_output=True, text=True)
        self.assertEqual(result.returncode == 0, success, result.stderr)
        return result.stderr

    def test_download_applies_all_patches_once(self):
        for _ in range(2):
            self.setup_deps("--no-ocr")
            self.assertEqual((self.src / self.html).read_bytes(), b"5\n")
        self.assertFalse((self.tp / "ppocr").exists())

    def test_download_rejects_damaged_archive(self):
        self.lock["mupdf"]["sha256"] = "0" * 64
        self.assertIn("SHA-256", self.setup_deps("--no-ocr", success=False))
        self.assertFalse(self.src.exists())

    def test_download_uses_pinned_mirror_if_upstream_unavailable(self):
        config = self.lock["mupdf"]
        config["mirror"] = config["url"]
        config["url"] = (self.cache / "missing.tar.gz").as_uri()
        self.setup_deps("--no-ocr")
        self.assertTrue((self.src / self.html).exists())

    def test_reuse_rejects_incorrect_existing_mupdf_library(self):
        name = "libmupdf.a"
        sha = write(self.cache / "mupdf/lib/x86_64" / name, b"expected")
        self.lock["mupdf"]["local_libraries"] = {"x86_64": {name: sha}}
        write(self.tp / "mupdf-prebuilt/lib/x86_64" / name, b"stale")
        self.assertIn("SHA-256", self.setup_deps("--no-ocr", "--reuse-local", self.cache, success=False))

    def test_reuse_rejects_modified_patch(self):
        write(self.tp / "mupdf/patches/2.patch", b"modified")
        self.assertIn("SHA-256", self.setup_deps("--no-ocr", "--reuse-local", self.cache, success=False))

    def test_reuse_completes_partial_source_without_replacing_existing_headers(self):
        path = "scripts/libjpeg/jconfig.h"
        write(self.cache / "mupdf-src" / path, b"same")
        dest = self.src / path
        write(dest, b"same")
        before = dest.stat()
        self.setup_deps("--no-ocr", "--reuse-local", self.cache)
        self.assertEqual(dest.stat().st_mtime_ns, before.st_mtime_ns)
        self.assertEqual((self.src / self.html).read_bytes(), b"5\n")

    def test_reuse_does_not_modify_original_or_copy_build_tree(self):
        write(self.cache / "mupdf-src/build/debug/obj", b"stale")
        self.setup_deps("--no-ocr", "--reuse-local", self.cache)
        self.assertEqual((self.cache / "mupdf-src" / self.html).read_bytes(), b"0\n")
        self.assertFalse((self.src / "build").exists())
        subprocess.run(["bash", self.root / "scripts/build_mupdf.sh", "--target", "linux-x86_64"], check=True)
        prebuilt = self.tp / "mupdf-prebuilt"
        for rel in ("include/mupdf/fitz.h", "harfbuzz/src/hb.h", "lib/linux-x86_64/libmupdf.a",
                    "lib/linux-x86_64/libmupdf-third.a"):
            self.assertTrue((prebuilt / rel).is_file(), rel)

    def test_ncnn_filters_android_abi_and_resolves_linux_soname(self):
        # The locked release archive can be independently verified from the local cache.
        self.lock["ncnn"]["local_android_library"] = "0" * 64
        for target, prefix, name in (("arm64-v8a", "arm64-v8a/", "libncnn.a"),
                                     ("linux-x86_64", "", "libncnn.so.1.0.20261020")):
            path = self.cache / (target + ".zip")
            with zipfile.ZipFile(path, "w") as archive:
                archive.writestr("ncnn/" + prefix + "include/ncnn/net.h", b"net")
                archive.writestr("ncnn/" + prefix + "include/ncnn/platform.h", b"#define NCNN_VERSION_NUMBER 20261020\n")
                archive.writestr("ncnn/" + prefix + "lib/" + name, b"library")
                archive.writestr("ncnn/x86/lib/libncnn.a", b"wrong")
                if not prefix:
                    archive.writestr("ncnn/lib/libncnn.so.1", name)
            self.lock["ncnn"]["archives"][target] = {"file": path.name, "sha256": hashlib.sha256(path.read_bytes()).hexdigest()}
            self.setup_deps("--ocr-target", target)
            library = self.tp / "ncnn" / target / "lib" / ("libncnn.a" if prefix else "libncnn.so.1")
            self.assertEqual(library.read_bytes(), b"library")
        self.assertEqual((self.tp / "ppocr/model").read_bytes(), b"model")

    @unittest.skipIf(sys.platform == "win32", "MinGW builds are supported on Windows")
    def test_linux_cannot_label_a_native_build_as_mingw(self):
        self.lock["ncnn"]["archives"]["mingw-x86_64"] = {"file": "unavailable.zip", "sha256": "0" * 64}
        self.assertIn("Windows", self.setup_deps("--ocr-target", "mingw-x86_64", success=False))


if __name__ == "__main__":
    unittest.main()
