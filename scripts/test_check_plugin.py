"""Verify the plugin gate rejects corrupt or stale native payloads."""
import io
import json
from pathlib import Path
import tempfile
import unittest
from zipfile import ZipFile

from check_plugin import check_plugin

class PluginTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.plugin = Path(tmp.name) / 'test.snplg'
        self.models = Path(tmp.name) / 'ppocr'
        self.models.mkdir()
        self.lib = b'\x7fELF\x02\x01' + bytes(12) + b'\xb7\x00'
        for stage in ('det', 'rec'):
            for ext in ('param', 'bin'):
                file = self.models / f'PP_OCRv5_mobile_{stage}.ncnn.{ext}'
                file.write_bytes(file.name.encode())
                self.lib += file.read_bytes()

    def pack(self, native, extra=False):
        apk = io.BytesIO()
        with ZipFile(apk, 'w') as inner:
            inner.writestr('lib/arm64-v8a/libdocucraft_jni.so', native)
            if extra:
                inner.writestr('lib/arm64-v8a/libomp.so', b'omp')
        with ZipFile(self.plugin, 'w') as outer:
            cfg = json.loads((Path(__file__).resolve().parents[1] / 'PluginConfig.json').read_text())
            cfg['iconPath'] = '/ic_print.png'
            outer.writestr('PluginConfig.json', json.dumps(cfg))
            outer.writestr('ic_print.png', b'icon')
            outer.writestr('app.npk', apk.getvalue())
            outer.writestr('index.bundle', b'js')

    def test_valid(self):
        self.pack(self.lib)
        check_plugin(self.plugin, self.models)

    def test_missing_model(self):
        self.pack(self.lib[:-1])
        with self.assertRaisesRegex(ValueError, 'model'):
            check_plugin(self.plugin, self.models)

    def test_extra_library(self):
        self.pack(self.lib, extra=True)
        with self.assertRaisesRegex(ValueError, 'libraries'):
            check_plugin(self.plugin, self.models)

    def test_wrong_architecture(self):
        self.pack(self.lib.replace(b'\xb7', b'\x3e'))
        with self.assertRaisesRegex(ValueError, 'arm64'):
            check_plugin(self.plugin, self.models)

if __name__ == '__main__':
    unittest.main()
