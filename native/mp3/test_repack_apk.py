import hashlib
import subprocess
import sys
import tempfile
import unittest
import warnings
import zipfile
from pathlib import Path

SCRIPT = Path(__file__).with_name("repack_apk.py")
TARGET = "lib/x86_64/libmp3lame.so"
ELF = b"\x7fELF" + b"replacement" * 100


class RepackApkTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.source = self.root / "source.apk"
        self.library = self.root / "libmp3lame.so"
        self.output = self.root / "unsigned.apk"
        self.library.write_bytes(ELF)
        with zipfile.ZipFile(self.source, "w") as z:
            z.writestr("classes.dex", b"original dex" * 123, compress_type=zipfile.ZIP_DEFLATED)
            z.writestr(TARGET, b"\x7fELF" + b"x" * 255, compress_type=zipfile.ZIP_STORED)
            z.writestr("assets/source.txt", b"source notice", compress_type=zipfile.ZIP_DEFLATED)
            z.writestr("META-INF/services/example", b"service")
            z.writestr("META-INF/MANIFEST.MF", b"old manifest")
            z.writestr("META-INF/CERT.SF", b"old sf")
            z.writestr("META-INF/CERT.RSA", b"old rsa")

    def run_repack(self, abi="x86_64"):
        return subprocess.run([sys.executable, str(SCRIPT), str(self.source),
                               str(self.library), abi, str(self.output)],
                              capture_output=True, text=True)

    def test_repack_preserves_input_and_unrelated_entries(self):
        original_hash = hashlib.sha256(self.source.read_bytes()).digest()
        result = self.run_repack()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(hashlib.sha256(self.source.read_bytes()).digest(), original_hash)
        with zipfile.ZipFile(self.source) as before, zipfile.ZipFile(self.output) as after:
            self.assertIsNone(before.testzip())
            self.assertIsNone(after.testzip())
            self.assertEqual(after.read(TARGET), ELF)
            self.assertEqual(set(after.namelist()), {
                "classes.dex", TARGET, "assets/source.txt", "META-INF/services/example"})
            for name in after.namelist():
                self.assertEqual(after.getinfo(name).compress_type,
                                 before.getinfo(name).compress_type)
                if name != TARGET:
                    self.assertEqual(after.read(name), before.read(name))

    def test_missing_abi_rejected(self):
        self.assertNotEqual(self.run_repack("arm64-v8a").returncode, 0)
        self.assertFalse(self.output.exists())

    def test_duplicate_entries_rejected(self):
        with warnings.catch_warnings():
            warnings.simplefilter("ignore", UserWarning)
            with zipfile.ZipFile(self.source, "a") as z:
                z.writestr(TARGET, b"duplicate")
        self.assertNotEqual(self.run_repack().returncode, 0)
        self.assertFalse(self.output.exists())

    def test_existing_output_not_overwritten(self):
        self.output.write_bytes(b"keep")
        self.assertNotEqual(self.run_repack().returncode, 0)
        self.assertEqual(self.output.read_bytes(), b"keep")

    def test_invalid_elf_rejected(self):
        self.library.write_bytes(b"not ELF" * 100)
        self.assertNotEqual(self.run_repack().returncode, 0)
        self.assertFalse(self.output.exists())
