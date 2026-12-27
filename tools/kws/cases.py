"""Capture all candidate windows. Count each utterance once including VAD misses."""
import argparse
import json
from pathlib import Path

import numpy as np

from audio import RATE, car, condition, detector, fan_noise, fleurs, segments, speech


def cases(root, split):
    vad = detector()
    backgrounds = {"clean": None, "white-10": None, "fan-10": fan_noise("dev")}
    if split == "test":
        drive = car(root)
        backgrounds = {"clean": None, "car-10": drive, "car-5": drive,
                       "white-10": None, "fan-10": fan_noise("test")}
    for i, (row, samples) in enumerate(speech(root, split)):
        for mode, bg in backgrounds.items():
            audio = condition(samples, mode, bg, np.random.default_rng(419 + i))
            yield dict(row, mode=mode), list(segments(vad, audio))
    if split == "test":
        for name, audio in (("korean", np.concatenate(list(fleurs(root, "test")))),
                            ("driving", drive), ("fan", backgrounds["fan-10"])):
            yield dict(mode=name, kind="continuous", seconds=len(audio) / RATE), list(segments(vad, audio))


def load(root, split):
    folder = root / split
    rows = json.loads((folder / "cases.json").read_text())
    with np.load(folder / "windows.npz") as data:
        for row in rows:
            yield row, [data[key] for key in row["windows"]]


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("data", type=Path)
    parser.add_argument("split", choices=["dev", "test"])
    args = parser.parse_args()
    folder = args.data / args.split
    folder.mkdir(exist_ok=True)
    rows, windows = [], {}
    for row, clips in cases(args.data, args.split):
        row["windows"] = []
        for clip in clips:
            key = str(len(windows))
            windows[key] = np.round(clip * 32768).clip(-32768, 32767).astype("<i2").astype("f") / 32768
            row["windows"].append(key)
        rows.append(row)
    np.savez(folder / "windows.npz", **windows)
    (folder / "cases.json").write_text(json.dumps(rows, ensure_ascii=False))
    print(args.split, len(rows), "cases", len(windows), "VAD windows")
