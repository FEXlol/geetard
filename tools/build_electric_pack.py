#!/usr/bin/env python3
"""Builds app/src/main/assets/electric.pack from FreePats "Electric Guitar FSBS (clean)" (CC0).

    git clone https://github.com/freepats/electric-guitar-FSBS-clean
    python3 tools/build_electric_pack.py electric-guitar-FSBS-clean

Needs numpy and ffmpeg. Format (big endian): "ELG1", u16 count, then per sample:
u8 midi note, u8 string (0 = low E), u8 layer (0 soft, 1 hard), u8 take, i32 length, Ogg Vorbis bytes.
"""
import glob, os, re, struct, subprocess, sys
import numpy as np

RATE, SECONDS, TAKES = 32000, 6.0, 2
NAMES = {"C": 0, "C#": 1, "D": 2, "D#": 3, "E": 4, "F": 5, "F#": 6, "G": 7, "G#": 8, "A": 9, "A#": 10, "B": 11}

def decode(path):
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", path, "-ac", "1", "-ar", str(RATE), "-f", "f32le", "-"],
                         capture_output=True, check=True).stdout
    return np.frombuffer(raw, np.float32).copy()

def pitch_error(x, midi):
    """semitones between the recording and the named note (autocorrelation, searched within +-0.7 semitone)"""
    f = 440.0 * 2 ** ((midi - 69) / 12)
    seg = x[int(0.15 * RATE):int(0.95 * RATE)].astype(np.float64)
    spec = np.fft.rfft(seg, 1 << 17)
    ac = np.fft.irfft(np.abs(spec) ** 2)
    # measure over several periods: much finer resolution than a single period on high notes
    k = max(1, int(f / 40))
    lo, hi = int(k * RATE / (f * 2 ** (0.7 / 12))), int(k * RATE / (f * 2 ** (-0.7 / 12))) + 2
    i = lo + int(np.argmax(ac[lo:hi]))
    a, b, c = ac[i - 1], ac[i], ac[i + 1]
    lag = i + 0.5 * (a - c) / (a - 2 * b + c)
    return 12 * np.log2(k * RATE / lag / f), (lo < i < hi - 1)

def prepare(path, midi):
    x = decode(path)
    start = int(np.argmax(np.abs(x) > 0.06 * np.abs(x).max()))       # trim to the pluck
    x = x[max(0, start - 32):]
    err, ok = pitch_error(x, midi)
    if ok and abs(err) < 0.6:                                          # correct to A = 440
        step = 2 ** (-err / 12)
        x = np.interp(np.arange(0, len(x) - 1, step), np.arange(len(x)), x).astype(np.float32)
    else:
        print("  pitch not corrected:", os.path.basename(path))
    x = x[:int(SECONDS * RATE)]
    fade = min(len(x), RATE)
    x[-fade:] *= np.linspace(1, 0, fade, dtype=np.float32) ** 2
    return x, err

def main(src, out):
    files = []
    for p in sorted(glob.glob(os.path.join(src, "samples", "bridge", "*.flac"))):
        m = re.match(r"([A-G]#?)(\d)_s(\d)_(soft_)?(\d+)\.flac$", os.path.basename(p))
        if not m or int(m[5]) > TAKES:
            continue
        midi = NAMES[m[1]] + 12 * (int(m[2]) + 1)
        if midi > 84:                                                   # above the top fret, and recorded ~60 cents sharp
            continue
        files.append((midi, int(m[3]) - 1, 0 if m[4] else 1, int(m[5]) - 1, p))
    entries = []
    for midi, string, layer, take, p in files:
        x, err = prepare(p, midi)
        # level match on the first half second; soft takes are kept a little quieter
        rms = np.sqrt(np.mean(x[:RATE // 2] ** 2))
        g = min((0.13 if layer else 0.10) / rms, 0.95 / np.abs(x).max())
        ogg = subprocess.run(["ffmpeg", "-v", "error", "-f", "f32le", "-ar", str(RATE), "-ac", "1", "-i", "-",
                              "-c:a", "libvorbis", "-q:a", "4", "-f", "ogg", "-"],
                             input=(x * g).astype(np.float32).tobytes(), capture_output=True, check=True).stdout
        entries.append((midi, string, layer, take, ogg))
        print(f"{os.path.basename(p):22s} midi {midi:3d}  was {err * 100:+5.0f} cents")
    with open(out, "wb") as f:
        f.write(b"ELG1" + struct.pack(">H", len(entries)))
        for midi, string, layer, take, ogg in entries:
            f.write(struct.pack(">BBBBi", midi, string, layer, take, len(ogg)) + ogg)
    print(len(entries), "samples,", os.path.getsize(out) // 1024, "KB ->", out)

if __name__ == "__main__":
    root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    main(sys.argv[1], os.path.join(root, "app/src/main/assets/electric.pack"))
