"""Exercise the built release plugin on a selected arm64 Android device without installing it."""
import argparse
import io
from ipaddress import IPv4Address
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile, ZIP_DEFLATED

from check_plugin import check_plugin, LIB

ROOT = Path(__file__).resolve().parents[1]

def compile_probe(work, sdk, adb_tools):
    classes = ROOT / 'android/app/build/tmp/kotlin-classes/release'
    if not (classes / 'me/laumss/docucraft/convert/DocConverter.class').exists():
        raise SystemExit('Build the release plugin first using ./buildPlugin.sh --variant release')
    gradle = Path(os.environ.get('GRADLE_USER_HOME', Path.home() / '.gradle'))
    stdlib = gradle / 'caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib'
    version = re.search(r'kotlin-gradle-plugin:([0-9.]+)', (ROOT / 'android/build.gradle').read_text())
    if not version:
        raise SystemExit('Kotlin version not found in android/build.gradle')
    kotlin = next((stdlib / version[1]).glob(f'*/kotlin-stdlib-{version[1]}.jar'), None)
    if not kotlin:
        raise SystemExit('Kotlin runtime missing in Gradle cache')
    android = sdk / 'platforms/android-35/android.jar'
    javac = Path(os.environ['JAVA_HOME']) / 'bin/javac' if os.environ.get('JAVA_HOME') else 'javac'
    cp = os.pathsep.join(map(str, (classes, android, kotlin)))
    subprocess.run([javac, '--release', '11', '-d', work, '-cp', cp,
                    ROOT / 'tests/device/DeviceCheck.java'], check=True)
    subprocess.run([adb_tools / 'd8', '--min-api', '27', '--lib', android, '--output',
                    work / 'probe.jar', *work.glob('*.class')], check=True)

def extract_release(work):
    package = ROOT / 'build/outputs/DocuCraft-release.snplg'
    check_plugin(package, ROOT / 'third_party/ppocr')
    with ZipFile(package) as plugin, ZipFile(io.BytesIO(plugin.read('app.npk'))) as apk:
        (work / 'libdocucraft_jni.so').write_bytes(apk.read(LIB))
        with ZipFile(work / 'release.jar', 'w', compression=ZIP_DEFLATED) as jar:
            for name in apk.namelist():
                if re.fullmatch(r'classes\d*\.dex', name):
                    jar.writestr(name, apk.read(name))

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--serial', required=True, help='Explicit device serial from adb devices')
    parser.add_argument('--printer', type=IPv4Address, help='Optional IPP preflight only, no Print-Job')
    args = parser.parse_args()
    sdk_root = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    if not sdk_root:
        raise SystemExit('Set ANDROID_HOME first')
    sdk = Path(sdk_root)
    adb = os.environ.get('ADB') or shutil.which('adb') or sdk / 'platform-tools/adb'

    def device(*cmd):
        return subprocess.run([adb, '-s', args.serial, *cmd], check=True, text=True,
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=120).stdout.strip()

    if 'arm64-v8a' not in device('shell', 'getprop ro.product.cpu.abilist').split(','):
        raise SystemExit('Expected an arm64 device')
    with tempfile.TemporaryDirectory() as temp:
        work = Path(temp)
        compile_probe(work, sdk, sdk / 'build-tools/35.0.0')
        extract_release(work)
        root = device('shell', 'mktemp -d /data/local/tmp/docucraft.XXXXXXXX')
        if not re.fullmatch(r'/data/local/tmp/docucraft\.[A-Za-z0-9]{8}', root):
            raise SystemExit('Unexpected device temporary path')
        try:
            for name in ('probe.jar', 'release.jar', 'libdocucraft_jni.so'):
                device('push', '-Z', work / name, f'{root}/{name}')
            opts = f' {args.printer}' if args.printer else ''
            command = (f'cd {root} && CLASSPATH={root}/probe.jar:{root}/release.jar '
                       f'app_process /system/bin DeviceCheck {root}{opts}')
            result = device('shell', command)
            print(result)
            if 'Device checks passed' not in result:
                raise SystemExit('No success report from device')
        finally:
            device('shell', f'rm -rf -- {root}')

if __name__ == '__main__':
    try:
        main()
    except subprocess.CalledProcessError as exc:
        raise SystemExit(exc.output or str(exc)) from exc
