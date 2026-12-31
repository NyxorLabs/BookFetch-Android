"""Verify every AAC and LAME chapter profile against the same single-track M4A."""
import argparse
import hashlib
import json
from pathlib import Path

from make_nero_m4a import CUTS
from verify_aac_m4b import RATE, SIGNAL_TOLERANCE_MS, TITLES
from verify_id3_split import compare_edges, measure
from verify_m4a_split import nero_source, verify as verify_aac
from verify_m4b_split import compare_signals, probe

AAC = (64000, 96000, 128000)
MP3 = ("cbr64", "cbr96", "cbr128", "vbr2", "vbr4", "vbr6", "vbr8")


def lame_header(path, mode):
    data = path.read_bytes()
    assert data[:3] == b"ID3"
    size = 0
    for byte in data[6:10]:
        assert byte < 128
        size = size * 128 + byte
    # MPEG-1 stereo, no CRC. LAME writes Info for CBR or Xing for VBR.
    frame = data[10 + size:]
    assert frame[:2] == b"\xff\xfb"
    xing = frame[36:]
    assert xing[4:8] == b"\x00\x00\x00\x0f"
    quality = int.from_bytes(xing[116:120], "big")
    if mode.startswith("vbr"):
        assert xing[:4] == b"Xing" and (100 - quality) // 10 == int(mode[3:]), (mode, quality)
    else:
        assert xing[:4] == b"Info"
    return xing[:4].decode(), quality


def verify_mp3(directory, reference, cuts):
    mode = directory.name
    files = sorted(directory.glob("*.mp3"))
    assert [f.name for f in files] == ["01.mp3", "02.mp3", "03.mp3"]
    report = dict(rate=RATE, cuts_frames=cuts, tolerance_ms=SIGNAL_TOLERANCE_MS, chapters=[])
    joined = reference[:0]
    for i, path in enumerate(files):
        meta = probe(path)
        assert meta["format"]["format_name"] == "mp3"
        tags = meta["format"]["tags"]
        assert tags["title"] == TITLES[i] and tags["track"] == f"{i+1}/3"
        header, quality = lame_header(path, mode)
        bitrate = int(meta["streams"][0]["bit_rate"])
        if mode.startswith("cbr"):
            assert bitrate == int(mode[3:]) * 1000
        else:
            assert 32000 <= bitrate <= 320000
        pcm, row = measure(path, meta, bitrate, cuts[i+1] - cuts[i])
        joined.extend(pcm)
        report["chapters"].append(dict(row, title=tags["title"], track=tags["track"],
                                       codec="mp3", header=header, quality=quality))
    compare_signals(reference, joined, cuts, report)
    compare_edges(reference, joined, report)
    return report


def verify(directory, lame):
    book = directory / "book.m4a"
    reference, cuts = nero_source(book)
    assert tuple(cuts) == CUTS
    assert probe(book)["format"]["tags"]["major_brand"] == "M4A "
    profiles = {f"aac{rate}": verify_aac(directory / f"aac{rate}", nero=(reference, cuts), target=rate)
                for rate in AAC}
    if lame:
        for mode in MP3:
            profiles[mode] = verify_mp3(directory / mode, reference, cuts)
    expected = {"book.m4a"} | {f"{mode}/0{i}." + ("m4a" if mode.startswith("aac") else "mp3")
                               for mode in profiles for i in range(1, 4)}
    actual = {str(f.relative_to(directory)) for f in directory.rglob("*") if f.suffix in (".m4a", ".mp3")}
    assert actual == expected
    report = dict(source=book.name, frames=len(reference) // 2, cuts_frames=cuts, profiles=profiles)
    (directory / "measurements.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    with (directory / "SHA256SUMS").open("w") as sums:
        for name in sorted(expected | {"measurements.json"}):
            print(hashlib.sha256((directory / name).read_bytes()).hexdigest(), name, sep="  ", file=sums)
    print("Fully decoded and checked", len(actual) - 1, "chapter outputs:", ", ".join(profiles))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("directory", type=Path)
    parser.add_argument("--lame", action="store_true")
    args = parser.parse_args()
    verify(args.directory, args.lame)
