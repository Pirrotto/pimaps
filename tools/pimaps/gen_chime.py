#!/usr/bin/env python3
# Generates android/app/src/main/res/raw/pimaps_chime.wav (PiMaps, Apache 2.0, same licence as the project):
#   python3 tools/pimaps/gen_chime.py android/app/src/main/res/raw/pimaps_chime.wav
# PiMaps chime: two short soft notes (E5 then A5), sine with a little 2nd harmonic, smooth envelopes.
import math, struct, wave, sys
SR = 44100
def note(freq, dur, peak):
    n = int(SR * dur)
    out = []
    attack = int(0.012 * SR)
    for i in range(n):
        t = i / SR
        # Envelope: raised-cosine attack, exponential-ish decay, raised-cosine tail to exact zero.
        if i < attack:
            env = 0.5 - 0.5 * math.cos(math.pi * i / attack)
        else:
            env = math.exp(-(t - attack / SR) * 9.0)
        tail = int(0.03 * SR)
        if i > n - tail:
            env *= 0.5 - 0.5 * math.cos(math.pi * (n - i) / tail)
        s = math.sin(2 * math.pi * freq * t) + 0.12 * math.sin(2 * math.pi * 2 * freq * t)
        out.append(peak * env * s / 1.12)
    return out
peak = 10 ** (-12 / 20)  # -12 dBFS: moderate
samples = note(659.25, 0.17, peak) + [0.0] * int(0.03 * SR) + note(880.0, 0.19, peak)
with wave.open(sys.argv[1], 'wb') as w:
    w.setnchannels(1); w.setsampwidth(2); w.setframerate(SR)
    w.writeframes(b''.join(struct.pack('<h', int(round(max(-1, min(1, s)) * 32767))) for s in samples))
print(len(samples) / SR, 's', max(abs(s) for s in samples), samples[0], samples[-1])
