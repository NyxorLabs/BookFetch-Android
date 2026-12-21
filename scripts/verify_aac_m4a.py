"""Measure the synthetic Android encode against the fully decoded reference MP3."""

import array
import json
import math
from pathlib import Path
import subprocess
import sys


def measure(path):
    probe = json.loads(subprocess.check_output([
        "ffprobe", "-v", "error", "-show_format", "-show_streams", "-of", "json", path]))
    stream, = probe["streams"]
    rate = int(stream["sample_rate"])
    channels = stream["channels"]
    assert (rate, channels) == (44100, 2), stream
    raw = subprocess.check_output(["ffmpeg", "-v", "error", "-xerror", "-i", path,
                                   "-map", "0:a:0", "-c:a", "pcm_s16le", "-f", "s16le", "-"])
    samples = array.array("h")
    samples.frombytes(raw)
    if sys.byteorder != "little":
        samples.byteswap()
    assert len(samples) % channels == 0
    # In each channel the 440 Hz body and terminal 2300 Hz marker are separated by 600 ms of silence.
    markers = []
    step = round(rate * 0.002)
    for channel in range(channels):
        pcm = samples[channel::channels]
        active = []
        for i in range(0, len(pcm), step):
            window = pcm[i:i + step]
            if math.sqrt(sum(x * x for x in window) / len(window)) > 700:
                active.append(i)
        start = active[0]
        breaks = [b for a, b in zip(active, active[1:]) if b - a > rate // 3]
        tail, = breaks
        end = min(active[-1] + step, len(pcm))
        signal = pcm[tail + step:end - step]
        crossings = sum(a <= 0 < b for a, b in zip(signal, signal[1:]))
        markers.append(dict(first_to_end_ms=(end - start) * 1000 / rate,
                            tail_ms=(end - tail) * 1000 / rate,
                            tail_hz=round(crossings * rate / len(signal), 1)))
    return dict(codec=stream["codec_name"], profile=stream.get("profile"), tag=stream["codec_tag_string"],
                container=probe["format"]["format_name"], rate=rate, channels=channels,
                stream_bps=int(stream["bit_rate"]), container_ms=float(probe["format"]["duration"]) * 1000,
                frames=len(samples) // channels, decoded_ms=len(samples) * 1000 / (channels * rate),
                markers=markers)


def main(source, directory):
    reference = measure(source)
    assert reference["codec"] == reference["container"] == "mp3"
    # Allow two AAC access units plus one MP3 frame for independent decoder priming and padding.
    tolerance = (2 * 1024 + 1152) * 1000 / reference["rate"]
    results = {}
    for rate in (64000, 128000):
        result = measure(directory / f"{rate // 1000}k.m4a")
        print(json.dumps(result), flush=True)
        assert result["codec"] == "aac" and result["profile"] == "LC"
        assert result["tag"] == "mp4a" and "mp4" in result["container"].split(",")
        assert abs(result["stream_bps"] / rate - 1) < 0.25
        for key in ("container_ms", "decoded_ms"):
            assert abs(result[key] - reference[key]) <= tolerance, key
        for actual, expected in zip(result["markers"], reference["markers"]):
            assert 2250 < actual["tail_hz"] < 2350
            assert 130 < expected["tail_ms"] < 145
            for key in ("tail_ms", "first_to_end_ms"):
                assert abs(actual[key] - expected[key]) <= 6, key
        results[rate] = result
    report = dict(duration_tolerance_ms=tolerance, marker_tolerance_ms=6, input=reference, outputs=results)
    (directory / "measurements.json").write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    main(Path(sys.argv[1]), Path(sys.argv[2]))
