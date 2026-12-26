"""Verify the chapter table and decoded signal of the synthetic M4B."""

from array import array
import json
import math
from pathlib import Path
import subprocess
import sys

RATE = 44100
FREQUENCIES = (400, 700, 1100)
TITLES = ("Увертюра", "Second chapter", "Финал")
SIGNAL_TOLERANCE_MS = 6
# One AAC block of final padding, plus the two leading priming blocks.
DURATION_TOLERANCE_MS = 3 * 1024 * 1000 / RATE


def decode(path):
    raw = subprocess.check_output(["ffmpeg", "-v", "error", "-xerror", "-i", path,
                                   "-map", "0:a:0", "-c:a", "pcm_s16le", "-f", "s16le", "-"])
    samples = array("h", raw)
    if sys.byteorder != "little":
        samples.byteswap()
    assert len(samples) % 2 == 0
    return samples


def transitions(pcm):
    # A 10 ms window contains an integer number of cycles for each test tone.
    window = RATE // 100
    step = round(RATE * 0.002)
    bases = [[(math.cos(2 * math.pi * freq * i / RATE), math.sin(2 * math.pi * freq * i / RATE))
              for i in range(window)] for freq in FREQUENCIES]
    runs = []
    for center in range(window // 2, len(pcm) - window // 2 + 1, step):
        samples = pcm[center - window // 2:center + window // 2]
        scores = [math.hypot(sum(x * c for x, (c, _) in zip(samples, base)),
                             sum(x * s for x, (_, s) in zip(samples, base))) for base in bases]
        best = max(range(len(scores)), key=scores.__getitem__)
        tone = best if scores[best] / window > 350 else None
        if not runs or runs[-1][0] != tone:
            runs.append((tone, center))
    runs.append((None, len(pcm)))
    return [(tone, start * 1000 / RATE, end * 1000 / RATE)
            for (tone, start), (_, end) in zip(runs, runs[1:]) if tone is not None]


def main(directory):
    book = directory / "book.m4b"
    probe = json.loads(subprocess.check_output([
        "ffprobe", "-v", "error", "-show_format", "-show_streams", "-show_chapters", "-of", "json", book]))
    stream, = probe["streams"]
    assert stream["codec_name"] == "aac" and stream["profile"] == "LC" and stream["codec_tag_string"] == "mp4a"
    assert (int(stream["sample_rate"]), stream["channels"]) == (RATE, 2)
    assert "mp4" in probe["format"]["format_name"].split(",")
    assert abs(int(stream["bit_rate"]) - 128000) <= 128000 * 0.25
    chapters = probe["chapters"]
    assert [chapter["tags"]["title"] for chapter in chapters] == list(TITLES)
    boundaries = [float(chapter["start_time"]) * 1000 for chapter in chapters]
    ends = [float(chapter["end_time"]) * 1000 for chapter in chapters]
    container_ms = float(probe["format"]["duration"]) * 1000
    assert boundaries[0] == 0 and ends[:-1] == boundaries[1:] and abs(ends[-1] - container_ms) <= 1

    frames = [len(decode(directory / f"{index:02}.mp3")) // 2 for index in range(1, 4)]
    input_ms = sum(frames) * 1000 / RATE
    priming_ms = 2048 * 1000 / RATE
    expected = [0, frames[0] * 1000 / RATE + priming_ms, sum(frames[:2]) * 1000 / RATE + priming_ms]
    pcm = decode(book)
    decoded_ms = len(pcm) * 1000 / (RATE * 2)
    signal = [transitions(pcm[channel::2]) for channel in range(2)]
    report = dict(codec="AAC-LC", container=probe["format"]["format_name"],
                  bitrate=int(stream["bit_rate"]), rate=RATE, channels=2, container_ms=container_ms,
                  input_frames=frames, input_ms=input_ms, decoded_frames=len(pcm) // 2, decoded_ms=decoded_ms,
                  titles=TITLES, boundaries_ms=boundaries, expected_boundaries_ms=expected, chapter_ends_ms=ends,
                  tone_runs_ms=signal, frequencies_hz=FREQUENCIES,
                  duration_tolerance_ms=DURATION_TOLERANCE_MS, signal_tolerance_ms=SIGNAL_TOLERANCE_MS)
    (directory / "measurements.json").write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n")
    print(json.dumps(report, ensure_ascii=False), flush=True)
    for actual, reference in zip(boundaries, expected):
        assert abs(actual - reference) <= 0.001, "Chapter boundary differs from the PCM clock"
    for duration in (decoded_ms, container_ms):
        assert abs(duration - input_ms) <= DURATION_TOLERANCE_MS, "Book duration"
    for runs in signal:
        assert [index for index, _, _ in runs] == [0, 1, 2], "Missing or unexpected signal"
        for (_, start, end), first, last in zip(runs, [priming_ms] + expected[1:], expected[1:] + [input_ms + priming_ms]):
            assert abs(start - first) <= SIGNAL_TOLERANCE_MS, "Signal onset"
            assert abs(end - last) <= SIGNAL_TOLERANCE_MS, "Signal tail"
        for left, right in zip(runs, runs[1:]):
            assert right[1] - left[2] <= 2.1, "Silence at chapter join"


if __name__ == "__main__":
    main(Path(sys.argv[1]))
