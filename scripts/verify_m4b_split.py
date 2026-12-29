"""Measure gapless MP3 chapters against the decoded AAC timeline, including its initial priming."""
import json
import math
from pathlib import Path
import subprocess
import sys

from verify_aac_m4b import RATE, SIGNAL_TOLERANCE_MS, TITLES, decode, transitions


def probe(path):
    return json.loads(subprocess.check_output([
        "ffprobe", "-v", "error", "-show_format", "-show_streams", "-show_chapters", "-of", "json", path]))


def compare_signals(reference, joined, cuts, report):
    assert len(joined) == len(reference)
    report["channels"] = []
    for channel in range(2):
        before, after = reference[channel::2], joined[channel::2]
        original, actual = transitions(before), transitions(after)
        assert [x[0] for x in original] == [x[0] for x in actual] == [0, 1, 2]
        for (_, a, b), (_, c, d) in zip(original, actual):
            assert max(abs(c-a), abs(d-b)) <= SIGNAL_TOLERANCE_MS
        # Compare phase as well as tone identity on both sides of each join.
        correlations = []
        for cut in cuts[1:-1]:
            for start in (cut - 882, cut):
                x, y = before[start:start+882], after[start:start+882]
                corr = sum(a*b for a, b in zip(x, y)) / math.sqrt(sum(a*a for a in x)*sum(b*b for b in y))
                assert corr >= 0.95, corr
                correlations.append(corr)
        report["channels"].append(dict(reference_ms=original, output_ms=actual, join_correlations=correlations))


def verify(directory):
    book = directory / "book.m4b"
    info = probe(book)
    source, = info["streams"]
    assert source["codec_name"] == "aac" and source["profile"] == "LC"
    assert int(source["sample_rate"]) == RATE and source["channels"] == 2
    assert [row["tags"]["title"] for row in info["chapters"]] == list(TITLES)
    reference = decode(book)
    cuts = [round(float(row["start_time"]) * RATE) for row in info["chapters"]] + [len(reference) // 2]
    files = sorted(directory.glob("*.mp3"))
    assert [p.name for p in files] == ["01.mp3", "02.mp3", "03.mp3"]
    report = dict(rate=RATE, cuts_frames=cuts, tolerance_ms=SIGNAL_TOLERANCE_MS, chapters=[])
    joined = reference[:0]
    for i, path in enumerate(files):
        meta = probe(path)
        stream, = meta["streams"]
        tags = meta["format"]["tags"]
        assert tags["title"] == TITLES[i] and tags["track"] == f"{i+1}/3"
        assert stream["codec_name"] == "mp3" and int(stream["bit_rate"]) == 128000
        assert int(stream["sample_rate"]) == RATE and stream["channels"] == 2
        # FFmpeg consumes each LAME Info frame's skip_samples and discard_padding.
        pcm = decode(path)
        frames = len(pcm) // 2
        assert frames == cuts[i+1] - cuts[i], (frames, cuts)
        joined.extend(pcm)
        report["chapters"].append(dict(name=path.name, title=tags["title"], frames=frames,
            decoded_ms=frames*1000/RATE, start_delay_ms=float(stream["start_time"])*1000,
            encoded_ms=float(stream["duration"])*1000, bitrate=int(stream["bit_rate"])))
    compare_signals(reference, joined, cuts, report)
    payload = json.dumps(report, ensure_ascii=False, indent=2)
    print(payload)
    (directory / "measurements.json").write_text(payload + "\n")


if __name__ == "__main__":
    verify(Path(sys.argv[1]))
