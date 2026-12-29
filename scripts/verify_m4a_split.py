"""Measure standalone AAC priming/padding, then compare the aligned content on both sides of each cut."""
import json
from pathlib import Path
import sys

from verify_aac_m4b import RATE, SIGNAL_TOLERANCE_MS, TITLES, decode, transitions
from verify_m4b_split import compare_signals, probe

BLOCK = 1024
PRIMING = 2 * BLOCK
BITRATE = 96000


def ms(frames):
    return frames * 1000 / RATE


def aac_stream(meta):
    stream, = meta["streams"]
    assert "mp4" in meta["format"]["format_name"].split(",")
    assert stream["codec_name"] == "aac" and stream["profile"] == "LC" and stream["codec_tag_string"] == "mp4a"
    assert (int(stream["sample_rate"]), stream["channels"]) == (RATE, 2)
    return stream


def verify(directory):
    book = directory / "book.m4b"
    info = probe(book)
    aac_stream(info)
    assert [row["tags"]["title"] for row in info["chapters"]] == list(TITLES)
    reference = decode(book)
    cuts = [round(float(row["start_time"]) * RATE) for row in info["chapters"]] + [len(reference) // 2]
    assert cuts[0] == 0 and all(a < b for a, b in zip(cuts, cuts[1:]))
    files = sorted(directory.glob("*.m4a"))
    assert [p.name for p in files] == ["01.m4a", "02.m4a", "03.m4a"]
    report = dict(rate=RATE, cuts_frames=cuts, tolerance_ms=SIGNAL_TOLERANCE_MS, bitrate_target=BITRATE,
                  priming_frames=PRIMING, priming_ms=ms(PRIMING), padding_limit_frames=BLOCK-1, chapters=[])
    joined = reference[:0]
    for i, path in enumerate(files):
        meta = probe(path)
        stream = aac_stream(meta)
        tags = meta["format"]["tags"]
        assert tags["title"] == TITLES[i] and tags["track"] == f"{i+1}/3", tags
        bitrate = int(stream["bit_rate"])
        assert abs(bitrate - BITRATE) <= BITRATE * 0.2, bitrate
        pcm = decode(path)
        frames = len(pcm) // 2
        expected = cuts[i+1] - cuts[i]
        padding = frames - PRIMING - expected
        container_ms = float(meta["format"]["duration"]) * 1000
        assert frames % BLOCK == 0 and 0 <= padding < BLOCK, (frames, expected, padding)
        assert abs(container_ms - ms(frames)) <= 1, (container_ms, ms(frames))
        # Measure the raw file too. Trimming for the comparison must not hide a repeated tone.
        runs = [transitions(pcm[channel::2]) for channel in range(2)]
        for channel in runs:
            assert [tone for tone, _, _ in channel] == [i], channel
            _, start, end = channel[0]
            assert start >= ms(PRIMING) - SIGNAL_TOLERANCE_MS and end <= ms(PRIMING + expected) + SIGNAL_TOLERANCE_MS
        report["chapters"].append(dict(name=path.name, title=tags["title"], track=tags["track"],
            codec=stream["profile"], container=meta["format"]["format_name"], bitrate=bitrate,
            source_frames=expected, source_ms=ms(expected), frames=frames, decoded_ms=ms(frames),
            container_ms=container_ms, delta_ms=ms(frames-expected), padding_frames=padding,
            padding_ms=ms(padding), raw_tones_ms=runs))
        joined.extend(pcm[2*PRIMING:2*(PRIMING+expected)])
    compare_signals(reference, joined, cuts, report)
    payload = json.dumps(report, ensure_ascii=False, indent=2)
    print(payload)
    (directory / "measurements.json").write_text(payload + "\n")


if __name__ == "__main__":
    verify(Path(sys.argv[1]))
