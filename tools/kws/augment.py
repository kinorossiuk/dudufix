"""Cache deterministic training features. Only training speakers enter this file."""
import argparse
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np
from scipy.signal import lfilter

from audio import RATE, crop, features, fleurs, mix, music, rms, speech


def setup(root):
    global songs, spoken, examples
    songs = music(root, False)
    spoken = np.concatenate(list(fleurs(root, "dev")))
    examples = list(speech(root, "train"))


def transform(x, rng):
    # Vary the portion of the pre-roll and post-roll that contains background only.
    active = np.flatnonzero(abs(x) > 0.025 * abs(x).max())
    x = x[active[0]:active[-1] + 1]
    x = np.interp(np.arange(0, len(x), rng.uniform(.86, 1.16)), np.arange(len(x)), x).astype("f")
    ref = rms(x)
    # Vary timing independently of pitch and room response.
    x = np.pad(x, (rng.integers(1800, 12400), rng.integers(1200, 5400)))[:40000]
    if rng.random() < .65:
        dry = x.copy()
        for _ in range(5):
            delay = rng.integers(80, 2100)
            x[delay:] += dry[:-delay] * rng.uniform(-.32, .32)
    if rng.random() < .45:
        x = lfilter([1.0], [1.0, rng.uniform(-.88, .45)], x).astype("f")
    if rng.random() < .85:
        choice = rng.integers(5)
        if choice == 0:
            noise = crop(songs, len(x), rng)
        elif choice == 1:
            noise = crop(spoken, len(x), rng)
        else:
            noise = rng.standard_normal(len(x), dtype="f")
            if choice > 2:
                noise = lfilter([1.0], [1.0, -rng.uniform(.7, .999)], noise).astype("f")
        x = mix(x, noise, rng.uniform(4 if choice < 2 else -1, 26), ref)
    return features(x)


def generate(index):
    rng = np.random.default_rng(8100 + index)
    data, labels = [], []
    for row, samples in examples:
        data.append(transform(samples, rng))
        labels.append(row["kind"] == "wake")
    for _ in range(140):
        wav = crop(spoken if rng.random() < .85 else songs, rng.integers(13000, 39000), rng)
        data.append(features(wav))
        labels.append(False)
    return np.stack(data), np.array(labels, dtype="f")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("data", type=Path)
    parser.add_argument("--copies", type=int, default=22)
    args = parser.parse_args()
    with ProcessPoolExecutor(3, initializer=setup, initargs=(args.data,)) as pool:
        xs, ys = zip(*pool.map(generate, range(args.copies)))
    np.savez(args.data / "train.npz", x=np.concatenate(xs), y=np.concatenate(ys))
    print(len(xs) * len(xs[0]), "training samples")
