import json
from pathlib import Path
import tempfile
import unittest
import zipfile

from verify_abi_apks import ABIS, APP_ID, LIBS, VARIANTS, archive_check, expected_codes, outputs


CODES = {"universal": 1040, "armeabi-v7a": 1041, "arm64-v8a": 1042,
         "x86": 1043, "x86_64": 1044}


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
                "versionCode": CODES[abi], "versionName": "1.1.0-alpha.1", "outputFile": filename,
            })

    def read_outputs(self):
        (self.root / "output-metadata.json").write_text(json.dumps(self.meta))
        return outputs(self.root, "1.1.0-alpha.1", 1040)

    def test_exact_five_outputs(self):
        self.assertEqual(set(self.read_outputs()), VARIANTS)

    def test_version_codes_order_and_next_candidate(self):
        self.assertEqual(expected_codes(1040), CODES)
        self.assertGreater(min(CODES.values()), 103)
        self.assertGreater(min(expected_codes(1050).values()), max(CODES.values()))
        for invalid in (103, 1030, 1041, 1044, 2_100_000_000, "1040", True):
            with self.subTest(base=invalid), self.assertRaises(ValueError):
                expected_codes(invalid)

    def test_reject_shared_or_swapped_version_codes(self):
        original = json.loads(json.dumps(self.meta))
        for mode in ("shared", "swapped", "old"):
            with self.subTest(mode=mode):
                self.meta = json.loads(json.dumps(original))
                entries = self.meta["elements"]
                if mode == "shared":
                    for entry in entries:
                        entry["versionCode"] = 1040
                elif mode == "swapped":
                    entries[0]["versionCode"], entries[1]["versionCode"] = (
                        entries[1]["versionCode"], entries[0]["versionCode"])
                else:
                    entries[0]["versionCode"] = 103
                with self.assertRaises(ValueError):
                    self.read_outputs()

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
