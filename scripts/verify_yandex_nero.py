"""Measure the actual named MediaStore files using the same PCM reference as the processor."""
import hashlib
import json
from pathlib import Path
import sys
import tempfile

from make_nero_m4a import CUTS
from verify_nero_m4a import AAC, TITLES, nero_source, probe, verify_aac, verify_mp3


def verify(directory):
    book = directory / "book.m4a"
    reference, cuts = nero_source(book)
    assert tuple(cuts) == CUTS
    profiles = {}
    evidence = [book]
    for mode in [f"aac{rate}" for rate in AAC] + ["cbr96", "vbr4"]:
        aac = mode.startswith("aac")
        ext = "m4a" if aac else "mp3"
        files = sorted((directory / mode).iterdir())
        assert [p.name for p in files] == [f"{i:02} - {title}.{ext}" for i, title in enumerate(TITLES, 1)]
        evidence.extend(files)
        # Keep the original display names in the artifact. The common measurements
        # expect numbered staging names, so alias the exact bytes for this call.
        with tempfile.TemporaryDirectory() as work:
            folder = Path(work) / mode
            folder.mkdir()
            for i, path in enumerate(files, 1):
                (folder / f"{i:02}.{ext}").symlink_to(path.resolve())
                tags = probe(path)["format"]["tags"]
                assert tags["album"] == "Nero book" and tags["artist"] == "Test Author", tags
            report = (verify_aac(folder, nero=(reference, cuts), target=int(mode[3:])) if aac
                      else verify_mp3(folder, reference, cuts))
            for row, path in zip(report["chapters"], files, strict=True):
                row.update(name=path.name, album="Nero book", artist="Test Author",
                           mime="audio/mp4" if aac else "audio/mpeg")
            profiles[mode] = report
    measurements = directory / "measurements.json"
    measurements.write_text(json.dumps(dict(source=book.name, frames=len(reference) // 2,
        cuts_frames=cuts, profiles=profiles), ensure_ascii=False, indent=2) + "\n")
    with (directory / "SHA256SUMS").open("w") as sums:
        for path in sorted(evidence + [measurements]):
            print(hashlib.sha256(path.read_bytes()).hexdigest(), path.relative_to(directory), sep="  ", file=sums)
    print("Fully decoded and verified", len(evidence) - 1, "MediaStore files")


if __name__ == "__main__":
    verify(Path(sys.argv[1]))
