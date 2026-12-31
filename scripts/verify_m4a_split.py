"""Measure standalone AAC priming/padding, then compare the aligned content on both sides of each cut."""
import argparse
import json
from pathlib import Path

from verify_aac_m4b import RATE, SIGNAL_TOLERANCE_MS, TITLES, decode, transitions
from verify_m4b_split import compare_signals, probe
from verify_id3_split import compare_edges, id3_source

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


def nero_source(book):
    info = probe(book)
    aac_stream(info)
    assert [row["tags"]["title"] for row in info["chapters"]] == list(TITLES)
    reference = decode(book)
    cuts = [round(float(row["start_time"]) * RATE) for row in info["chapters"]] + [len(reference) // 2]
    assert cuts[0] == 0 and all(a < b for a, b in zip(cuts, cuts[1:]))
    return reference, cuts


def verify(directory, id3=False, *, nero=None, target=BITRATE):
    if id3:
        reference, source, times, cuts = id3_source(directory / "book.mp3")
    elif nero is not None:
        reference, cuts = nero
    else:
        reference, cuts = nero_source(directory / "book.m4b")
    files = sorted(directory.glob("*.m4a"))
    assert [p.name for p in files] == ["01.m4a", "02.m4a", "03.m4a"]
    report = dict(rate=RATE, cuts_frames=cuts, tolerance_ms=SIGNAL_TOLERANCE_MS, bitrate_target=target,
                  priming_frames=PRIMING, priming_ms=ms(PRIMING), padding_limit_frames=BLOCK-1, chapters=[])
    if id3:
        report.update(source=source, cuts_ms=times)
    joined = reference[:0]
    for i, path in enumerate(files):
        meta = probe(path)
        stream = aac_stream(meta)
        tags = meta["format"]["tags"]
        assert tags["title"] == TITLES[i] and tags["track"] == f"{i+1}/3", tags
        bitrate = int(stream["bit_rate"])
        assert abs(bitrate - target) <= target * 0.2, bitrate
        pcm = decode(path)
        frames = len(pcm) // 2
        expected = cuts[i+1] - cuts[i]
        padding = frames - PRIMING - expected
        container_ms = float(meta["format"]["duration"]) * 1000
        assert frames % BLOCK == 0 and 0 <= padding < BLOCK, (frames, expected, padding)
        assert abs(container_ms - ms(frames)) <= 1, (container_ms, ms(frames))
        # Measure the raw file too. Trimming for the comparison must not hide a repeated tone.
        # A final partial analysis window can still include the last tone. Let the
        # detector see silence past EOF instead of counting all AAC padding as sound.
        raw = pcm
        if id3 or nero is not None:
            raw = pcm[:]
            raw.extend([0] * (2 * (RATE // 100)))
        runs = [transitions(raw[channel::2]) for channel in range(2)]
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
    if id3 or nero is not None:
        compare_edges(reference, joined, report)
    if nero is not None:
        return report
    payload = json.dumps(report, ensure_ascii=False, indent=2)
    print(payload)
    (directory / "measurements.json").write_text(payload + "\n")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("directory", type=Path)
    parser.add_argument("--id3", action="store_true", help="use the gapless ID3 MP3 timeline")
    args = parser.parse_args()
    verify(args.directory, args.id3)
