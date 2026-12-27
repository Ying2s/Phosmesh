"""Rebuild the two mechanical clicks from damped resonances and seeded noise."""

import math
from pathlib import Path
import random
import struct
import wave

RATE = 22050
RAW = Path(__file__).resolve().parents[1] / "apps/android/app/res/raw"


def render(name, frames, frequency, peak):
    noise = random.Random(frames)
    samples = []
    for i in range(frames):
        t = i / RATE
        phase = math.tau * frequency * t
        strike = noise.uniform(-1, 1) * math.exp(-1900 * t)
        body = math.sin(phase) + 0.48 * math.sin(phase * 2.39)
        envelope = math.exp(-5 * i / frames) * min(1, (frames - 1 - i) / 25)
        samples.append((strike + body * envelope) * min(1, i / 3))
    gain = peak / max(map(abs, samples))
    with wave.open(str(RAW / f"ruler_tick_{name}.wav"), "wb") as audio:
        audio.setparams((1, 2, RATE, frames, "NONE", "not compressed"))
        audio.writeframes(struct.pack(f"<{frames}h", *(round(x * gain) for x in samples)))


if __name__ == "__main__":
    render("normal", 264, 1760, 24575)
    render("accent", 396, 1270, 27852)
