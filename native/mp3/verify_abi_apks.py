"""Fail closed unless Gradle emitted five independently verified standalone APKs."""
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import zipfile
from release_notices import verify_apk

ABIS = frozenset(("arm64-v8a", "armeabi-v7a", "x86_64", "x86"))
VARIANTS = ABIS | {"universal"}
VERSION_OFFSETS = {"universal": 0, "armeabi-v7a": 1, "arm64-v8a": 2,
                   "x86": 3, "x86_64": 4}
LIBS = ("libmp3lame.so", "libbookfetch_lame_jni.so")
APP_ID = "ru.nyxor.bookfetch"
CERT = "2367aa6a945101b1844203fa9c03c5014ac9f703335c09399e5b4a58bb552840"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def expected_codes(base):
    require(type(base) is int and 1040 <= base <= 2_099_999_990 and base % 10 == 0,
            "Invalid versionCode base")
    return {variant: base + offset for variant, offset in VERSION_OFFSETS.items()}


def outputs(directory, version, code):
    codes = expected_codes(code)
    meta = json.loads((directory / "output-metadata.json").read_text())
    require(meta["applicationId"] == APP_ID, "Unexpected metadata application ID")
    found = {}
    paths = set()
    for entry in meta["elements"]:
        filters = entry["filters"]
        if not filters:
            variant = "universal"
        else:
            require(len(filters) == 1 and filters[0]["filterType"] == "ABI",
                    "Unexpected output filters")
            variant = filters[0]["value"]
            require(variant in ABIS, "Unknown ABI")
        require(variant not in found, "Duplicate variant")
        require(entry["versionName"] == version and entry["versionCode"] == codes[variant],
                f"Unexpected metadata version for {variant}")
        filename = entry["outputFile"]
        require(Path(filename).name == filename and filename.endswith(".apk"),
                "Unexpected APK path")
        path = directory / filename
        require(path.is_file() and not path.is_symlink() and path not in paths,
                "Missing, linked or duplicate APK")
        paths.add(path)
        found[variant] = path
    require(set(found) == VARIANTS, "Missing ABI variants")
    require(set(directory.glob("*.apk")) == paths, "Unlisted APK outputs")
    return found


def archive_check(path, variant, notices):
    expected = ABIS if variant == "universal" else {variant}
    with zipfile.ZipFile(path) as apk:
        names = apk.namelist()
        require(len(names) == len(set(names)), "Duplicate ZIP entries")
        actual = {name.split("/")[1] for name in names
                  if name.startswith("lib/") and name.endswith(".so")}
        require(actual == expected, f"Unexpected native ABIs: {actual}")
        for abi in expected:
            for lib in LIBS:
                require(apk.getinfo(f"lib/{abi}/{lib}").file_size > 0,
                        f"Empty {abi}/{lib}")
        for notice in notices:
            require(apk.read(f"assets/licenses/lame/{notice.name}") ==
                    notice.read_bytes(), f"Notice differs: {notice.name}")


def run(tool, *args):
    return subprocess.check_output([str(tool), *map(str, args)], text=True)


def verify(directory, root, tools, version, code):
    found = outputs(directory, version, code)
    codes = expected_codes(code)
    notices = sorted((root / "assets/licenses/lame").glob("*"))
    require({"COPYING", "LICENSE", "SOURCE.txt"} <= {p.name for p in notices},
            "Required staged LAME notices missing")
    verified = {}
    for variant, path in sorted(found.items()):
        archive_check(path, variant, notices)
        repo = Path(__file__).resolve().parents[2]
        with zipfile.ZipFile(path) as apk:
            verify_apk(apk, (root / "assets/licenses/THIRD_PARTY_NOTICES.txt").read_bytes())
            for name, original in (
                ("bookfetch-license.txt", repo / "LICENSE"),
                ("bookfetch-notice.txt", repo / "NOTICE.md"),
                ("yandex-book-api.txt", repo / "app/src/main/assets/licenses/yandex-book-api.txt"),
            ):
                require(apk.read("assets/licenses/" + name) == original.read_bytes(),
                        f"Project/third-party notice differs: {name}")
        badging = run(tools / "aapt", "dump", "badging", path)
        package = next(line for line in badging.splitlines() if line.startswith("package:"))
        fields = dict(re.findall(r"(\w+)='([^']*)'", package))
        require(fields.get("name") == APP_ID and fields.get("versionName") == version
                and fields.get("versionCode") == str(codes[variant]), f"Wrong APK identity for {variant}")
        require("sdkVersion:'26'" in badging.splitlines(), "Wrong minSdk")
        require("targetSdkVersion:'36'" in badging.splitlines(), "Wrong targetSdk")
        require("split" not in fields, "Not a standalone APK")
        sig = run(tools / "apksigner", "verify", "--print-certs", path)
        digests = re.findall(r"^Signer #\d+ certificate SHA-256 digest: (\w+)$", sig, re.M)
        require(digests == [CERT], "Unexpected signing certificate")
        run(tools / "zipalign", "-c", "-P", "16", "4", path)
        verified[variant] = (path, sig)
        print(f"Verified {variant}: {path.stat().st_size} bytes", flush=True)
    # Copy only after every variant passed. No APK modification or re-signing.
    dest = root / "signed-apks"
    dest.mkdir()
    checksums = []
    signatures = []
    for variant, (path, sig) in verified.items():
        name = f"BookFetch-{version}-{variant}.apk"
        target = dest / name
        shutil.copyfile(path, target)
        with target.open("rb") as stream:
            digest = hashlib.file_digest(stream, "sha256").hexdigest()
        checksums.append(f"{digest}  {name}\n")
        signatures.append(f"{name}\n{sig}\n")
    source = root / "corresponding-source"
    (source / "candidate-apk.sha256").write_text("".join(checksums))
    (source / "candidate-signature.txt").write_text("".join(signatures))


if __name__ == "__main__":
    directory, root, tools, version, code = sys.argv[1:]
    verify(Path(directory), Path(root), Path(tools), version, int(code))
