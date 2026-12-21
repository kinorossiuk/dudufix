"""Reference streaming inference for calibration and parity with Kotlin."""
import numpy as np
import torch

from audio import HANN, WINDOW, condition, features, read_audio, speech


def candidate_pairs(signal):
    x = np.round(signal * 32768).clip(-32768, 32767).astype("f") / 32768
    x = np.pad(x[:len(x) // WINDOW * WINDOW], (46 * WINDOW, 0))
    energy = (abs(np.fft.rfft(x.reshape(-1, WINDOW) * HANN))[:, 10:120] ** 2).sum(1)
    frames = np.lib.stride_tricks.sliding_window_view(energy, 46)[::4]
    quiet = frames[:, -13:].max(1) < frames.max(1) * .12
    cache = {}

    def vector(step):
        if step not in cache:
            start = step * 4 * WINDOW
            cache[step] = features(x[start:start + 46 * WINDOW])
        return cache[step]

    for i in np.flatnonzero(quiet):
        if i >= 4:
            yield i * 4, vector(i - 3), vector(i - 2)


def replay_pairs(signal):
    # Retain enough prior PCM for two earlier logits at each chunk boundary.
    block_count = len(signal) // WINDOW
    for start in range(0, block_count, 1200):
        base = max(0, start - 60)
        chunk = signal[base * WINDOW:(start + 1200) * WINDOW]
        for step, left, right in candidate_pairs(chunk):
            if base + step > start:
                yield base + step, left, right


def development(root):
    tracks = {"clean": None, "white-10": None, "music-10": read_audio((root / "dev.ogg").read_bytes())}
    examples, owner, labels = [], [], []
    for i, (row, samples) in enumerate(speech(root, "dev")):
        for mode, bg in tracks.items():
            signal = condition(samples, mode, bg, np.random.default_rng(419 + i))
            for _, a, b in candidate_pairs(signal):
                examples.extend((a, b))
                owner.append(len(labels))
            labels.append(row["kind"] == "wake")
    return torch.from_numpy(np.stack(examples)), np.array(owner), np.array(labels)


@torch.inference_mode()
def verify(root, split):
    import csv
    from itertools import islice
    from train import Kws
    from replay import samples
    torch.set_num_threads(1)
    state = torch.load(root / "best.pt", weights_only=True)
    model = Kws()
    model.load_state_dict(state["weights"])
    model.eval()
    differences, total = 0, 0
    with (root / f"{split}-hits.csv").open() as src:
        for (label, signal), result in zip(samples(root, split), csv.reader(src), strict=True):
            pairs = replay_pairs(signal)
            first = -1
            while batch := list(islice(pairs, 128)):
                x = torch.from_numpy(np.stack([x for _, a, b in batch for x in (a, b)]))
                logits = model(x).reshape(-1, 2).amin(1)
                first = next((p[0] for p, v in zip(batch, logits) if v >= state["threshold"]), -1)
                if first != -1:
                    break
            if first != int(result[0]):
                print("mismatch", label, first, result[0])
                differences += 1
            total += 1
    print(split, total, "cases,", differences, "first-frame differences")
    if differences:
        raise SystemExit(1)


if __name__ == "__main__":
    import argparse
    from pathlib import Path
    parser = argparse.ArgumentParser()
    parser.add_argument("data", type=Path)
    parser.add_argument("split", choices=["test", "dev", "mms", "continuous"])
    args = parser.parse_args()
    verify(args.data, args.split)
