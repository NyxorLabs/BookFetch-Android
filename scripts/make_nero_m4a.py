"""Generate the three-tone AAC-LC test book without edit lists or a second chapter track."""
import math
from pathlib import Path
import struct
import subprocess
import tempfile

from verify_aac_m4b import RATE, FREQUENCIES, TITLES

CUTS = (0, 34266, 74794, 129 * 1024)


def make(path):
    pcm = bytearray()
    for hz, start, end in zip(FREQUENCIES, CUTS, CUTS[1:]):
        for i in range(end - start):
            sample = round(8000 * math.sin(2 * math.pi * hz * i / RATE))
            pcm.extend(struct.pack("<hh", sample, sample))
    with tempfile.TemporaryDirectory() as work:
        raw = Path(work) / "tones.aac"
        book = Path(work) / "tones.m4a"
        subprocess.run(["ffmpeg", "-v", "error", "-f", "s16le", "-ar", str(RATE), "-ac", "2",
                        "-i", "-", "-c:a", "aac", "-b:a", "128k", "-f", "adts", raw], input=pcm, check=True)
        data = raw.read_bytes()
        # Drop FFmpeg's single priming packet before muxing this exact number of AAC blocks.
        first = (int.from_bytes(data[3:6], "big") >> 5) & 8191
        raw.write_bytes(data[first:])
        subprocess.run(["ffmpeg", "-v", "error", "-i", raw, "-c:a", "copy", "-use_editlist", "0",
                        "-map_metadata", "-1", "-fflags", "+bitexact", book], check=True)
        data = bytearray(book.read_bytes())
    table = bytearray(struct.pack(">IIB", 1 << 24, 0, len(TITLES)))
    for frame, title in zip(CUTS, TITLES):
        name = title.encode()
        table.extend(struct.pack(">QB", round(frame * 10000000 / RATE), len(name)) + name)
    atom = struct.pack(">I4s", len(table) + 8, b"chpl") + table
    # Append only to trailing boxes so no media offsets change.
    for kind in (b"moov", b"udta"):
        pos = data.rindex(kind) - 4
        size, = struct.unpack_from(">I", data, pos)
        assert pos + size == len(data)
        struct.pack_into(">I", data, pos, size + len(atom))
    path.write_bytes(data + atom)


if __name__ == "__main__":
    make(Path("app/src/androidTest/assets/nero-chapters.m4a"))
