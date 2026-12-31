"""Measure the synthetic ID3 chapter outputs against a gapless decode of the input MP3."""
import json
import math
from pathlib import Path
import subprocess
import sys

from verify_aac_m4b import RATE, SIGNAL_TOLERANCE_MS, TITLES, decode
from verify_m4b_split import compare_signals, probe


def measure(path, metadata, bitrate, expected_frames):
    stream, = metadata["streams"]
    assert stream["codec_name"] == "mp3" and int(stream["bit_rate"]) == bitrate
    assert int(stream["sample_rate"]) == RATE and stream["channels"] == 2
    packets = json.loads(subprocess.check_output([
        "ffprobe", "-v", "error", "-select_streams", "a:0", "-show_packets",
        "-show_entries", "packet=side_data_list", "-of", "json", path]))["packets"]
    side = [s for p in packets for s in p.get("side_data_list", []) if s["side_data_type"] == "Skip Samples"]
    skip = sum(s["skip_samples"] for s in side)
    padding = sum(s["discard_padding"] for s in side)
    coded = len(packets) * 1152  # MPEG-1 Layer III at the fixture sample rate
    pcm = decode(path)
    frames = len(pcm) // 2
    assert skip > 0 and padding > 0
    assert coded - skip - padding == frames == expected_frames, (path, coded, skip, padding, frames, expected_frames)
    return pcm, dict(name=path.name, bitrate=bitrate, frames=frames, decoded_ms=frames*1000/RATE,
                     encoded_ms=coded*1000/RATE, skip_samples=skip, discard_padding=padding)


def id3_source(book):
    info = probe(book)
    times = [0, 777, 1696, 3000]
    assert [row["tags"]["title"] for row in info["chapters"]] == list(TITLES)
    for i, row in enumerate(info["chapters"]):
        assert row["time_base"] == "1/1000" and [row["start"], row["end"]] == times[i:i+2]
    cuts = [(ms * RATE + 500) // 1000 for ms in times]
    reference, source = measure(book, info, 128000, cuts[-1])
    return reference, source, times, cuts


def compare_edges(reference, joined, report):
    for channel, row in enumerate(report["channels"]):
        edges = []
        for start in (0, len(reference) // 2 - 882):
            x = reference[start*2+channel:(start+882)*2:2]
            y = joined[start*2+channel:(start+882)*2:2]
            corr = sum(a*b for a, b in zip(x, y)) / math.sqrt(sum(a*a for a in x)*sum(b*b for b in y))
            assert corr >= 0.95, corr
            edges.append(corr)
        row["edge_correlations"] = edges


def verify(directory):
    book = directory / "book.mp3"
    reference, source, times, cuts = id3_source(book)
    files = sorted(p for p in directory.glob("*.mp3") if p != book)
    assert [p.name for p in files] == ["01.mp3", "02.mp3", "03.mp3"]
    report = dict(rate=RATE, source=source, cuts_ms=times, cuts_frames=cuts,
                  tolerance_ms=SIGNAL_TOLERANCE_MS, chapters=[])
    joined = reference[:0]
    for i, path in enumerate(files):
        meta = probe(path)
        tags = meta["format"]["tags"]
        assert tags["title"] == TITLES[i] and tags["track"] == f"{i+1}/3"
        pcm, row = measure(path, meta, 96000, cuts[i+1] - cuts[i])
        joined.extend(pcm)
        report["chapters"].append(dict(row, title=tags["title"], track=tags["track"]))
    compare_signals(reference, joined, cuts, report)
    compare_edges(reference, joined, report)
    payload = json.dumps(report, ensure_ascii=False, indent=2)
    print(payload)
    (directory / "measurements.json").write_text(payload + "\n")


if __name__ == "__main__":
    verify(Path(sys.argv[1]))
