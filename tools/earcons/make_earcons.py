#!/usr/bin/env python3
"""Synthesizes Purple's earcons (PLAN.md "Sheet layout") as small Ogg Vorbis files.

Own tones, no licensing: ~200 ms each, peak about -18 dBFS, 48 kHz mono.
  listen_start   rising two-note   (E5 -> A5)
  session_end    falling two-note  (A5 -> E5)
  confirm_prompt double tick
  error          low falling glide (330 -> 220 Hz)

Usage: tools/earcons/make_earcons.sh  (wraps this with ffmpeg from nixpkgs)
       python3 make_earcons.py <out_dir>   writes WAVs; encode them to OGG afterwards.
"""
import math
import struct
import sys
import wave

RATE = 48_000
PEAK = 10 ** (-18 / 20)  # -18 dBFS


def envelope(i, n, attack, release):
    a = int(RATE * attack)
    r = int(RATE * release)
    if i < a:
        return i / a
    if i > n - r:
        return max(0.0, (n - i) / r)
    return 1.0


def tone(freq_start, freq_end, dur, attack=0.008, release=0.05):
    n = int(RATE * dur)
    out, phase = [], 0.0
    for i in range(n):
        f = freq_start + (freq_end - freq_start) * i / n
        phase += 2 * math.pi * f / RATE
        # Soft timbre: fundamental plus a quiet octave.
        s = math.sin(phase) + 0.25 * math.sin(2 * phase)
        out.append(s / 1.25 * envelope(i, n, attack, release))
    return out


def silence(dur):
    return [0.0] * int(RATE * dur)


def tick(dur=0.025):
    return tone(1400, 1400, dur, attack=0.002, release=0.018)


EARCONS = {
    "earcon_listen_start": lambda: tone(659.25, 659.25, 0.09) + silence(0.015) + tone(880.0, 880.0, 0.11),
    "earcon_session_end": lambda: tone(880.0, 880.0, 0.09) + silence(0.015) + tone(659.25, 659.25, 0.11),
    "earcon_confirm_prompt": lambda: tick() + silence(0.07) + tick() + silence(0.02),
    "earcon_error": lambda: tone(330.0, 220.0, 0.22, release=0.08),
}


def write_wav(path, samples):
    peak = max(abs(s) for s in samples) or 1.0
    scaled = [int(32767 * PEAK * s / peak) for s in samples]
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(b"".join(struct.pack("<h", s) for s in scaled))


if __name__ == "__main__":
    out = sys.argv[1]
    for name, make in EARCONS.items():
        write_wav(f"{out}/{name}.wav", make())
        print(name)
