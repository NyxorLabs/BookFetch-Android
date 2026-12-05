#!/usr/bin/env python3
"""Replace one native library, strip old signatures, leave APK unsigned."""
import argparse
import copy
import re
import shutil
import zipfile
from pathlib import Path

ABIS = {"arm64-v8a", "armeabi-v7a", "x86_64", "x86"}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("library", type=Path)
    parser.add_argument("abi", choices=sorted(ABIS))
    parser.add_argument("output", type=Path)
    a = parser.parse_args()
    if a.output.exists() or a.output.resolve() in (a.apk.resolve(), a.library.resolve()):
        parser.error("Output must be a new file")
    target = f"lib/{a.abi}/libmp3lame.so"
    if a.library.stat().st_size < 64:
        parser.error("Replacement is too small")
    with a.library.open("rb") as lib:
        if lib.read(4) != b"\x7fELF":
            parser.error("Replacement is not an ELF library")
    try:
        with zipfile.ZipFile(a.apk) as source:
            names = source.namelist()
            if len(names) != len(set(names)) or target not in names:
                raise ValueError("APK has duplicate entries or no requested library")
            with zipfile.ZipFile(a.output, "x", allowZip64=True) as out:
                for info in source.infolist():
                    # APK v2/v3 signing blocks are not ZIP entries and are not
                    # copied; strip v1 signature files without other META-INF data.
                    if re.fullmatch(r"META-INF/(MANIFEST\.MF|[^/]+\.(SF|RSA|DSA|EC)|SIG-[^/]+)",
                                    info.filename, flags=re.IGNORECASE):
                        continue
                    # ZipFile.open(..., "w") mutates the passed ZipInfo,
                    # including its header offset, size and CRC. Never give it
                    # the source archive's own metadata object.
                    output_info = copy.copy(info)
                    reader = a.library.open("rb") if info.filename == target else source.open(info)
                    with reader as src, out.open(output_info, "w") as dst:
                        shutil.copyfileobj(src, dst, 1024 * 1024)
    except Exception:
        a.output.unlink(missing_ok=True)
        raise
    print("Unsigned replacement APK written; align and sign with your own key.")


if __name__ == "__main__":
    main()
