"""Package the exact LICENSE-002 audit text and verify the audited dependency set."""
import hashlib
import json
from pathlib import Path
import re
import shutil
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[2]
AUDIT = ROOT / "docs/licenses"
NOTICE_HASH = "3dd097f05ffeaf6dbc9ab5f9a74051db3cc184b2e136ca799257f9a1f9f14df8"
BASELINE = b"Audited distribution: 1.0.0-rc.9 (b404afb5d397c198fefd9201b7b68c1538aff260)"
PSL_HASH = "9af43e9995ec749e7a30eec4e5a87770d7e2027847084a07cca82060eff0c791"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def inventory():
    return json.loads((AUDIT / "dependencies.json").read_bytes())


def coordinates(graph):
    result = set()
    for line in graph.splitlines():
        match = re.match(r"^[ |\\]*[+\\]--- (.+)$", line)
        if not match:
            continue
        value = match.group(1).strip()
        require("FAILED" not in value and "(n)" not in value,
                "Unresolved dependency: " + value)
        if value.endswith(" (c)"):
            continue
        value = re.sub(r" \(\*\)$", "", value)
        # First-party module; still audit every external dependency below it.
        if value in {"project :provider-api", "project :core", "project :core-android", "project :provider-yandex"}:
            continue
        parts = value.split(" -> ")
        require(len(parts) <= 2, "Unexpected dependency substitution: " + value)
        selected = parts[-1]
        if len(parts) == 2 and ":" not in selected:
            selected = ":".join(parts[0].split(":")[:2]) + ":" + selected
        require(re.fullmatch(r"[^:\s]+:[^:\s]+:[^:\s]+", selected) is not None,
                "Unrecognized dependency coordinate: " + selected)
        result.add(selected)
    require(bool(result), "Empty resolved dependency graph")
    return result


def verify_graph(path):
    expected = {item["coordinate"] for item in inventory()["dependencies"]}
    actual = coordinates(path.read_text())
    require(actual == expected, "Dependency audit must be updated: added=" +
            str(sorted(actual - expected)) + ", removed=" + str(sorted(expected - actual)))
    print(f"Verified {len(actual)} audited dependency coordinates")


def rendered_notice(version, commit):
    original = (AUDIT / "THIRD_PARTY_NOTICES.txt").read_bytes()
    require(hashlib.sha256(original).hexdigest() == NOTICE_HASH,
            "Original audited notice changed")
    require(original.count(BASELINE) == 1, "Audit header missing or duplicated")
    require(re.fullmatch(r"[0-9a-f]{40}", commit) is not None, "Invalid source commit")
    require(re.fullmatch(r"[0-9A-Za-z.\-]+", version) is not None, "Invalid version")
    header = (f"Distribution: {version} ({commit})\n".encode() + BASELINE)
    return original.replace(BASELINE, header, 1)


def stage(work, version, commit):
    assets = work / "assets/licenses"
    source = work / "corresponding-source"
    output = rendered_notice(version, commit)
    (assets / "THIRD_PARTY_NOTICES.txt").write_bytes(output)
    (source / "THIRD_PARTY_NOTICES.txt").write_bytes(output)
    shutil.copyfile(AUDIT / "dependencies.json", source / "dependencies.json")
    shutil.copyfile(ROOT / "native/mp3/DISTRIBUTION.md", source / "BUILD.md")


def verify_apk(apk, expected_notice):
    require(apk.read("assets/licenses/THIRD_PARTY_NOTICES.txt") == expected_notice,
            "Packaged third-party notices differ")
    for path, digest in inventory()["apk_license_files"].items():
        # SOURCE.txt identifies the new commit and is checked against staged bytes
        # by verify_abi_apks.py, rather than against the RC.9 digest.
        if path == "assets/licenses/lame/SOURCE.txt":
            continue
        require(hashlib.sha256(apk.read(path)).hexdigest() == digest,
                "Audited original notice differs: " + path)
    require(hashlib.sha256(apk.read("okhttp3/internal/publicsuffix/publicsuffixes.gz")).hexdigest() == PSL_HASH,
            "Audited public suffix data changed")


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "graph":
        verify_graph(Path(sys.argv[2]))
    elif len(sys.argv) == 5 and sys.argv[1] == "stage":
        stage(Path(sys.argv[2]), sys.argv[3], sys.argv[4])
    else:
        raise SystemExit("Usage: release_notices.py graph GRAPH | stage WORK VERSION COMMIT")
