"""Check the actual host package, including OCR data after ELF stripping."""
import io
import json
from pathlib import Path
import sys
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
LIB = 'lib/arm64-v8a/libdocucraft_jni.so'

def check_plugin(path, models):
    with ZipFile(path) as outer:
        if outer.testzip() or len(outer.namelist()) != len(set(outer.namelist())):
            raise ValueError('Damaged or duplicate plugin entries')
        config = json.loads(outer.read('PluginConfig.json'))
        expected = json.loads((ROOT / 'PluginConfig.json').read_text(encoding='utf-8'))
        for key in ('pluginID', 'pluginKey', 'name', 'versionCode', 'versionName',
                    'jsMainPath', 'nativeCodePackage', 'reactPackages'):
            if config[key] != expected[key]:
                raise ValueError(f'Unexpected plugin metadata: {key}')
        for item in (config['iconPath'].lstrip('/'), config['jsMainPath'] + '.bundle'):
            if not outer.getinfo(item).file_size:
                raise ValueError(f'Empty plugin entry: {item}')
        with ZipFile(io.BytesIO(outer.read('app.npk'))) as apk:
            libs = [p for p in apk.namelist() if p.endswith('.so')]
            if libs != [LIB]:
                raise ValueError(f'Unexpected native libraries: {libs}')
            library = apk.read(LIB)
    if not library.startswith(b'\x7fELF\x02\x01') or library[18:20] != b'\xb7\x00':
        raise ValueError('JNI is not a little-endian arm64 ELF')
    for stage in ('det', 'rec'):
        for ext in ('bin', 'param'):
            file = models / f'PP_OCRv5_mobile_{stage}.ncnn.{ext}'
            blob = file.read_bytes()
            if not blob or blob not in library:
                raise ValueError(f'Missing OCR model data: {file.name}')

if __name__ == '__main__':
    if len(sys.argv) < 2:
        sys.exit('Usage: python3 scripts/check_plugin.py FILE.snplg [...]')
    for filename in sys.argv[1:]:
        check_plugin(Path(filename), ROOT / 'third_party/ppocr')
        print(f'{filename}: metadata, bundle, single arm64 JNI and both OCR models verified')
