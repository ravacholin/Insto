"""Writes the sound of the imminent-rain notice: a few drops and a short rain. Synthesized, no samples of others.
Usage: python3 scripts/make-rain-sound.py app/src/main/res/raw/insto_rain.ogg (needs ffmpeg with libvorbis)."""
import math, random, struct, subprocess, sys, tempfile, wave

RATE, SECONDS = 44100, 2.8
rng = random.Random(27)
n = int(RATE * SECONDS)
mix = [0.0] * n

def smooth(x):
    x = min(1.0, max(0.0, x))
    return x * x * (3 - 2 * x)

# The bed: noise between some 700 and 5,000 Hz, breathing a little.
low = high = high2 = 0.0
a_low = 1 - math.exp(-2 * math.pi * 700 / RATE)
a_high = 1 - math.exp(-2 * math.pi * 5000 / RATE)
for i in range(n):
    t = i / RATE
    white = rng.uniform(-1, 1)
    high += a_high * (white - high)
    high2 += a_high * (high - high2)
    low += a_low * (high2 - low)
    bed = smooth((t - 0.15) / 0.75) * smooth((SECONDS - t) / 1.1)
    mix[i] += (high2 - low) * 0.42 * bed * (1 + 0.15 * math.sin(2 * math.pi * 1.3 * t))

def drop(at, freq, gain, decay):
    """A bubble: a short tone that rises a little as it fades."""
    phase = 0.0
    for k in range(min(int(decay * 7 * RATE), n - int(at * RATE))):
        t = k / RATE
        phase += 2 * math.pi * freq * (1 + 4.5 * t) / RATE
        mix[int(at * RATE) + k] += gain * math.sin(phase) * math.exp(-t / decay) * min(1.0, t / 0.0015)

# Three clear drops, the ones that are recognized, and many small ones behind.
for at, freq, gain in ((0.02, 1150, 0.62), (0.20, 1560, 0.50), (0.46, 930, 0.56)):
    drop(at, freq, gain, 0.030)
t = 0.55
while t < SECONDS - 0.45:
    fade = smooth((SECONDS - t) / 1.2)
    drop(t, rng.uniform(900, 3200), rng.uniform(0.05, 0.26) * fade, rng.uniform(0.006, 0.020))
    t += rng.expovariate(26)

peak = max(abs(v) for v in mix)
pcm = b"".join(struct.pack("<h", int(v / peak * 0.89 * 32767)) for v in mix)
with tempfile.NamedTemporaryFile(suffix=".wav") as tmp:
    with wave.open(tmp.name, "wb") as out:
        out.setnchannels(1); out.setsampwidth(2); out.setframerate(RATE); out.writeframes(pcm)
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", tmp.name, "-c:a", "libvorbis", "-q:a", "4",
                    "-fflags", "+bitexact", "-flags:a", "+bitexact", "-map_metadata", "-1", sys.argv[1]], check=True)
