"""Write a raw 16-bit replay stream and its case labels for Replay.kt."""
import argparse
import csv
import json
from pathlib import Path
import struct

import numpy as np
from audio import car, condition, crop, fan_noise, fleurs, mix, rms, speech


def synthetic(root, split):
    if split == "mms":
        for row in json.loads((root / "mms/manifest.json").read_text()):
            yield row, np.load(root / "mms" / row["file"])
    else:
        yield from speech(root, split)


def samples(root, split):
    if split == "continuous":
        for label, sig in (("korean", np.concatenate(list(fleurs(root, "test")))),
                           ("driving", car(root)), ("fan", fan_noise("test"))):
            yield [label, "", "continuous", ""], sig
        return
    if split == "cabin":
        # Same mix as the command stress test but with independent offsets. Warm
        # up the endpoint detector with two seconds of continuous background.
        road, fan = car(root), fan_noise("test")
        for i, (row, x) in enumerate(speech(root, "test")):
            x = x * (.3 / max(abs(x).max(), 1e-5))
            padded = np.pad(x, (32000, 20000))
            driving = crop(road, len(padded), np.random.default_rng(52877 + i))
            blowing = crop(fan, len(padded), np.random.default_rng(91761 + i))
            background = driving / rms(driving) + .8 * blowing / rms(blowing)
            for db in (5, 0, -5):
                signal = mix(padded, background, db, rms(x))
                yield [f"cabin{db:+d}", row["sid"], row["kind"], row["text"]], signal
        return
    if split == "overlap":
        # Speech from other speakers plus a fan. No music or user recordings.
        other = np.concatenate([x for row, x in speech(root, "dev") if row["kind"] == "normal"])
        fan = fan_noise("test")
        for i, (row, x) in enumerate(speech(root, "test")):
            x = x * (.3 / max(abs(x).max(), 1e-5))
            padded = np.pad(x, (16000, 16000))
            noise = crop(fan, len(padded), np.random.default_rng(419 + i))
            talk = crop(other, len(padded), np.random.default_rng(1529 + i))
            for db in (12, 6, 0):
                signal = mix(mix(padded, noise, 10, rms(x)), talk, db, rms(x))
                yield [f"speech-{db}", row["sid"], row["kind"], row["text"]], signal
        return
    drive = car(root)
    backgrounds = {"clean": None, "car-10": drive, "car-5": drive,
                   "white-10": None, "fan-10": fan_noise("dev" if split == "dev" else "test")}
    for i, (row, x) in enumerate(synthetic(root, split)):
        for mode, bg in backgrounds.items():
            signal = condition(x, mode, bg, np.random.default_rng(419 + i))
            yield [mode, row["sid"], row["kind"], row["text"]], signal


def prepare(root, split):
    with (root / f"{split}.pcm").open("wb") as data, (root / f"{split}-labels.csv").open("w") as out:
        writer = csv.writer(out)
        data.write(struct.pack(">I", 0))
        count = 0
        for label, signal in samples(root, split):
            blocks = len(signal) // 512
            writer.writerow(label)
            data.write(struct.pack(">I", blocks))
            data.write(np.round(signal[:blocks * 512] * 32768).clip(-32768, 32767).astype("<i2").tobytes())
            count += 1
        data.seek(0)
        data.write(struct.pack(">I", count))


def confirmations(root, split):
    from evaluate import zipformer
    verify = zipformer(True)
    accepted = {}
    total = 0
    with (root / f"{split}.pending").open("rb") as src:
        while header := src.read(12):
            case, block, size = struct.unpack(">III", header)
            x = np.frombuffer(src.read(2 * size), dtype=">i2").astype("f") / 32768
            if verify(x):
                accepted.setdefault(case, []).append(block)
            total += 1
    print("Zipformer rechecks", total)
    return accepted


def report(root, split):
    accepted = confirmations(root, split)
    out = (root / f"{split}-results.csv").open("w")
    writer = csv.writer(out)
    writer.writerow(["mode", "speaker", "kind", "text", "direct", "verified", "first_block"])
    totals = {}
    wakes = {}
    with (root / f"{split}-labels.csv").open() as labels, (root / f"{split}-hits.csv").open() as hits:
        for i, (row, result) in enumerate(zip(csv.reader(labels), csv.reader(hits), strict=True)):
            mode, sid, kind, text = row
            first, count, blocks, nanos = map(int, result)
            matches = accepted.get(i, [])
            confirmed = min(([first] if first > 0 else []) + matches, default=-1)
            writer.writerow(row + [first, min(matches, default=-1), confirmed])
            count += len(matches)
            if split == "continuous":
                print(mode, blocks * .032, "seconds,", count, "wakes, CPU wall time", round(nanos / 1e9, 2))
                continue
            stats = totals.setdefault(mode, np.zeros(4, dtype=int))
            offset = 0 if kind == "wake" else 2
            stats[offset:offset + 2] += [int(confirmed != -1), 1]
            if kind == "wake":
                plain = text.rstrip(".!?")
                group = ("short" if plain in ("픽스", "픽쓰") else
                         "long" if plain in ("픽스야", "픽쓰야") else "variant")
                bucket = wakes.setdefault(mode, {}).setdefault(group, [0, 0])
                bucket[0] += int(confirmed != -1)
                bucket[1] += 1
            if offset == 2 and count:
                print("false", mode, sid, text)
    out.close()
    for key, s in totals.items():
        print(key, "wake", s[0], "/", s[1], "false", s[2], "/", s[3], wakes.get(key, {}))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("data", type=Path)
    parser.add_argument("split", choices=["dev", "test", "mms", "continuous", "overlap", "cabin"])
    parser.add_argument("--report", action="store_true")
    args = parser.parse_args()
    (report if args.report else prepare)(args.data, args.split)
