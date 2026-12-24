"""Check public build recipes and attribution without downloading SDKs."""
import json
from pathlib import Path
import re
import subprocess
import unittest

ROOT = Path(__file__).resolve().parents[1]

def read(name):
    return (ROOT / name).read_text(encoding="utf-8")

class ReleaseDocs(unittest.TestCase):
    def test_build_recipes(self):
        readme = read("README.md")
        commands = "\n".join(re.findall(r"^```(?:bash|sh|powershell)\n(.*?)^```",
                                        readme, re.M | re.S))
        for target in json.loads(read("scripts/deps.lock.json"))["ncnn"]["archives"]:
            self.assertIn(f"scripts/setup_deps.py --ocr-target {target}", commands)
        for target in ("linux-x86_64", "android-arm64-v8a"):
            self.assertIn(f"bash scripts/build_mupdf.sh --target {target}", commands)
        self.assertIn("./scripts/build_mupdf.ps1", commands)
        presets = json.loads(read("CMakePresets.json"))
        for item in presets["buildPresets"]:
            preset = item["name"]
            self.assertIn(f"cmake --preset {item['configurePreset']}", commands)
            self.assertIn(f"cmake --build --preset {preset}", commands)
            self.assertIn(f"build/{preset}/cli/docucraft-cli", readme)
        for variant in ("dev", "release"):
            self.assertIn(f"./buildPlugin.sh --variant {variant}", commands)
        self.assertIn("DOCUCRAFT_REQUIRE_OCR=ON", commands)
        self.assertIn("scripts/check_plugin.py", commands)

    def test_notice_covers_runtime_pins(self):
        notice = read("NOTICE")
        lock = json.loads(read("scripts/deps.lock.json"))
        packages = json.loads(read("package.json"))
        self.assertIn(packages["license"], notice)
        for package, version in packages["dependencies"].items():
            self.assertIn(f"{package} {version}", notice)
        self.assertIn(read("third_party/mupdf/VERSION").strip(), notice)
        self.assertIn(Path(lock["mupdf"]["url"]).name, notice)
        self.assertIn(f'ncnn {lock["ncnn"]["version"]}', notice)
        self.assertIn(lock["ppocr"]["base"], notice)
        for dependency in re.findall(r'^\s*implementation "([^"]+)"',
                                     read("android/app/build.gradle"), re.M):
            self.assertIn(dependency.replace("${rnVersion}", packages["dependencies"]["react-native"]),
                          notice)

    def test_notice_cites_vendored_licenses(self):
        paths = subprocess.check_output(["git", "ls-files", "third_party"], cwd=ROOT,
                                        text=True).splitlines()
        licenses = [path for path in paths if re.fullmatch(
            r"third_party/([^/]+/|ncnn-)(LICENSE(\.\w+)?|COPYING|PATENTS)", path)]
        self.assertIn("third_party/ncnn-LICENSE.txt", licenses)
        notice = read("NOTICE")
        for path in licenses:
            self.assertIn(path, notice)

if __name__ == "__main__":
    unittest.main()
