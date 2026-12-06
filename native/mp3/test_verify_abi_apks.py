import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from verify_abi_apks import ABIS, APP_ID, LIBS, VARIANTS, archive_check, outputs


class AbiVerificationTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.meta = {"applicationId": APP_ID, "elements": []}
        for abi in sorted(VARIANTS):
            filename = abi + ".apk"
            (self.root / filename).touch()
            self.meta["elements"].append({
                "filters": [] if abi == "universal" else [{"filterType": "ABI", "value": abi}],
                "versionCode": 98, "versionName": "1.0.0-rc.5", "outputFile": filename,
            })

    def read_outputs(self):
        (self.root / "output-metadata.json").write_text(json.dumps(self.meta))
        return outputs(self.root, "1.0.0-rc.5", 98)

    def test_exact_five_outputs(self):
        self.assertEqual(set(self.read_outputs()), VARIANTS)

    def test_missing_duplicate_wrong_version_or_unlisted(self):
        original = json.loads(json.dumps(self.meta))
        for mode in ("missing", "duplicate", "version", "extra", "path", "unknown"):
            with self.subTest(mode=mode):
                self.meta = json.loads(json.dumps(original))
                extra = self.root / "extra.apk"
                if extra.exists():
                    extra.unlink()
                if mode == "missing":
                    self.meta["elements"].pop()
                elif mode == "duplicate":
                    self.meta["elements"].append(self.meta["elements"][0])
                elif mode == "version":
                    self.meta["elements"][0]["versionCode"] = 99
                elif mode == "extra":
                    extra.touch()
                elif mode == "path":
                    self.meta["elements"][0]["outputFile"] = "../outside.apk"
                else:
                    self.meta["elements"][0]["filters"] = [{"filterType": "ABI", "value": "unknown"}]
                with self.assertRaises(ValueError):
                    self.read_outputs()

    def test_archive_abi_and_notice_inventory(self):
        notice = self.root / "COPYING"
        notice.write_bytes(b"synthetic notice")
        path = self.root / "synthetic.apk"
        for mode in ("universal", "arm64-v8a", "extra", "missing", "notice"):
            with self.subTest(mode=mode):
                expected = "universal" if mode == "universal" else "arm64-v8a"
                abis = ABIS if mode == "universal" else {"arm64-v8a"}
                if mode == "extra":
                    abis = abis | {"x86"}
                with zipfile.ZipFile(path, "w") as archive:
                    for abi in abis:
                        for lib in LIBS:
                            if mode != "missing" or lib != LIBS[0]:
                                archive.writestr(f"lib/{abi}/{lib}", b"synthetic lib")
                    archive.writestr("assets/licenses/lame/COPYING",
                                     b"wrong" if mode == "notice" else notice.read_bytes())
                if mode in ("universal", "arm64-v8a"):
                    archive_check(path, expected, [notice])
                else:
                    with self.assertRaises((ValueError, KeyError)):
                        archive_check(path, expected, [notice])
