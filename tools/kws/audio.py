"""16 kHz mono audio, Silero endpointing and the features used by WakeWordDetector."""
import io
import json
from pathlib import Path
import tarfile
import zipfile

import numpy as np
from scipy.signal import lfilter, resample_poly
import soundfile as sf

ASSETS = Path("app/src/main/assets/voice")
RATE, WINDOW, HOP, BANDS, STEPS = 16000, 512, 256, 40, 96
HANN = np.hanning(WINDOW).astype("f")


def filters():
    edges = 700 * (np.geomspace(1 + 100 / 700, 1 + 7600 / 700, BANDS + 2) - 1)
    freq = np.fft.rfftfreq(WINDOW, 1 / RATE)[:, None]
    slopes = (freq - edges[:-1]) / np.diff(edges)
    return np.maximum(0, np.minimum(slopes[:, :-1], 1 - slopes[:, 1:])).astype("f")


MEL = filters()


def features(x):
    frames = np.lib.stride_tricks.sliding_window_view(x, WINDOW)[::HOP]
    power = abs(np.fft.rfft(frames * HANN)) ** 2
    mel = power @ MEL
    db = np.log(np.maximum(mel, max(mel.max() * 1e-6, 1e-15)))
    db -= db.mean(0)
    t = np.linspace(0, len(db) - 1, STEPS)
    left = t.astype(int)
    frac = (t - left)[:, None]
    return ((db[left] * (1 - frac) + db[np.ceil(t).astype(int)] * frac) * 0.25).astype("f")


def speech(root, split):
    folder = root / "speech"
    for row in json.loads((folder / "manifest.json").read_text()):
        if row["split"] == split:
            yield row, np.load(folder / row["file"])


def read_audio(raw):
    samples, sr = sf.read(io.BytesIO(raw), dtype="float32")
    assert samples.ndim == 1
    return resample_poly(samples, RATE, sr) if sr != RATE else samples


def fan_noise(split):
    """Independent low-frequency noise for training and replay, without vehicle test leakage."""
    rng = np.random.default_rng({"train": 1801, "dev": 1802, "test": 1803}[split])
    signal = rng.standard_normal(60 * RATE, dtype="f")
    return lfilter([1.0], [1.0, -.96], signal).astype("f")


def car(root):
    with zipfile.ZipFile(root / "TCAR_16k.zip") as data:
        return read_audio(data.read("TCAR/ch01.wav"))


def fleurs(root, split):
    with tarfile.open(root / f"fleurs-ko-{split}.tar.gz", "r|gz") as data:
        for member in data:
            if member.name.endswith(".wav") and member.isfile():
                yield read_audio(data.extractfile(member).read())


def crop(wav, length, rng):
    start = rng.integers(len(wav) - length + 1)
    return wav[start:start + length]


def rms(wav):
    return max(1e-7, np.sqrt(np.mean(wav * wav)))


def mix(speech, noise, snr, level):
    x = speech + noise * (level / rms(noise) * 10 ** (-snr / 20))
    return x / max(1.0, np.max(np.abs(x)) * 1.01)


def detector():
    import sherpa_onnx as sherpa
    config = sherpa.VadModelConfig()
    config.silero_vad.model = str(ASSETS / "silero_vad.onnx")
    config.silero_vad.min_speech_duration = 0.2
    config.silero_vad.min_silence_duration = 0.45
    config.silero_vad.max_speech_duration = 5
    return sherpa.VoiceActivityDetector(config, buffer_size_in_seconds=25)


def segments(vad, audio):
    vad.reset()
    base = 0
    for i in range(0, len(audio) - WINDOW + 1, WINDOW):
        vad.accept_waveform(audio[i:i + WINDOW])
        if not vad.empty():
            seg = vad.front
            start = base + seg.start
            end = i + WINDOW
            yield audio[max(base, start - 8800):min(end, start + len(seg.samples) + 1600)]
            vad.reset()
            base = end


def condition(wave, mode, background, rng):
    x = wave * (0.3 / max(abs(wave).max(), 1e-5))
    padded = np.pad(x, (RATE, RATE))
    if mode == "clean":
        return padded
    noise = (rng.standard_normal(len(padded), dtype="f") if background is None
             else crop(background, len(padded), rng))
    return mix(padded, noise, int(mode.split("-")[-1]), rms(x))
