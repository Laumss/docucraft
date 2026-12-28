"""Check the standalone APK entry point, permissions and native library."""
from pathlib import Path
import os
import subprocess
import sys
import zipfile

def check(apk):
    aapt = Path(os.environ["ANDROID_HOME"]) / "build-tools/35.0.0/aapt"
    info = subprocess.check_output([aapt, "dump", "badging", apk], text=True)
    for required in ("package: name='me.laumss.docucraft.standalone'",
                     "launchable-activity: name='me.laumss.docucraft.StandaloneActivity'",
                     "sdkVersion:'27'", "application-icon-"):
        if required not in info:
            raise SystemExit(f"Missing {required}")
    if "uses-permission" in info:
        raise SystemExit("Unexpected permission in standalone APK")
    with zipfile.ZipFile(apk) as package:
        libs = [name for name in package.namelist() if name.endswith(".so")]
        if libs != ["lib/arm64-v8a/libdocucraft_jni.so"]:
            raise SystemExit(f"Unexpected native libraries {libs}")
        if any("ppocr" in name.lower() or name.endswith(".bundle") for name in package.namelist()):
            raise SystemExit("Unexpected model or React Native bundle")
        if b"PP_OCRv5_mobile_det" in package.read(libs[0]):
            raise SystemExit("Unexpected embedded OCR model")
    print("Standalone APK checks passed")

if __name__ == "__main__":
    check(sys.argv[1])
