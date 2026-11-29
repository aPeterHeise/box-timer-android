"""Synthesize the original Box Timer cues as mono PCM WAV."""
import math
import random
import struct
import wave
from pathlib import Path

RATE = 44100
OUT = Path(__file__).resolve().parents[1] / "app/src/main/res/raw"
RNG = random.Random(613)

def bell(t, frequency):
    return sum(
        gain * math.sin(math.tau * frequency * partial * t) * math.exp(-decay * t)
        for partial, gain, decay in ((1, 0.48, 9), (1.51, 0.25, 13), (2.16, 0.16, 18), (3.0, 0.11, 26))
    )

def tone(t, frequency):
    return (math.sin(math.tau * frequency * t) + 0.17 * math.sin(math.tau * 2 * frequency * t)) / 1.17

def wood(t, frequency):
    return (0.6 * tone(t, frequency) + 0.4 * RNG.uniform(-1, 1)) * math.exp(-75 * t)

def write(name, ms, notes):
    samples = []
    for i in range(round(RATE * ms / 1000)):
        t = i / RATE
        value = 0.0
        for offset, duration, frequency, sound in notes:
            local = t - offset
            if 0 <= local < duration:
                edge = min(1, local / 0.005, (duration - local) / 0.035)
                value += 0.78 * edge * sound(local, frequency)
        samples.append(round(max(-1, min(1, value)) * 32767))
    with wave.open(str(OUT / (name + ".wav")), "wb") as file:
        file.setparams((1, 2, RATE, 0, "NONE", "not compressed"))
        file.writeframes(struct.pack("<" + "h" * len(samples), *samples))

write("bell_start", 550, [(0, .55, 830, bell)])
write("bell_end", 670, [(0, .28, 698, bell), (.26, .41, 698, bell)])
write("bell_finish", 950, [(0, .26, 698, bell), (.26, .26, 698, bell), (.52, .43, 620, bell)])
write("bell_exchange", 550, [(0, .20, 698, bell), (.19, .36, 830, bell)])
write("wood", 420, [(0, .08, 720, wood), (.14, .08, 720, wood), (.28, .10, 720, wood)])
write("tick", 100, [(0, .075, 1260, tone)])
write("resume", 220, [(0, .20, 650, tone)])
write("cue", 180, [(0, .15, 1640, tone)])
write("cue_double", 350, [(0, .11, 1640, tone), (.17, .11, 1640, tone)])
write("cue_rise", 320, [(0, .11, 1230, tone), (.13, .16, 1880, tone)])
write("digital_start", 340, [(0, .13, 660, tone), (.15, .17, 990, tone)])
write("digital_end", 500, [(0, .17, 575, tone), (.23, .21, 425, tone)])
write("digital_finish", 730, [(0, .14, 575, tone), (.20, .14, 515, tone), (.41, .27, 395, tone)])
write("digital_exchange", 370, [(0, .12, 425, tone), (.14, .20, 820, tone)])
write("digital_warning", 380, [(0, .08, 990, tone), (.12, .08, 990, tone), (.24, .09, 990, tone)])
write("digital_tick", 95, [(0, .07, 1530, tone)])
