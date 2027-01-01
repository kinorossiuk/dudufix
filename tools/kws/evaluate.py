"""Compare Stable and the wake-biased Zipformer using identical VAD windows."""
import argparse
import csv
from pathlib import Path
import re
import unicodedata

import numpy as np
import sherpa_onnx as sherpa

from audio import ASSETS
from cases import load


def zipformer(weighted, *, stable=False):
    bias = dict(decoding_method="modified_beam_search", max_active_paths=8, hotwords_score=1.1 if stable else 2.) if weighted else {}
    recognizer = sherpa.OfflineRecognizer.from_transducer(
        encoder=str(ASSETS / "encoder.onnx"), decoder=str(ASSETS / "decoder.onnx"),
        joiner=str(ASSETS / "joiner.onnx"), tokens=str(ASSETS / "tokens.txt"),
        num_threads=2, modeling_unit="cjkchar", **bias)

    recheck = zipformer(True, stable=True) if stable and not weighted else None

    def decode(x):
        if len(x) > 40000:
            return False
        stream = recognizer.create_stream(hotwords="▁ 픽 스 야/▁ 픽 스" if weighted else "")
        stream.accept_waveform(16000, x)
        recognizer.decode_stream(stream)
        text = "".join(unicodedata.normalize("NFKC", stream.result.text).split())
        if recheck and text.rstrip(".!?。") in {"믹스", "픽6", "피엑스"}:
            return recheck(x)
        return bool(re.fullmatch("(?:[픽빅피][스쓰]야?|믹스야)[,，>.!?。]*", text))
    return decode


def evaluate(root, name):
    decode = zipformer(name == "weighted", stable=name == "stable")
    totals = {}
    with (root / (name + ".csv")).open("w") as out:
        writer = csv.writer(out)
        writer.writerow(["mode", "sid", "kind", "text", "windows", "accepted"])
        for row, windows in load(root, "test"):
            mode, kind = row["mode"], row["kind"]
            count = sum(decode(x) for x in windows)
            writer.writerow([mode, row.get("sid"), kind, row.get("text"), len(windows), count])
            if kind == "continuous":
                print(name, mode, round(row["seconds"], 1), "s", len(windows), "windows", count, "false")
                continue
            stats = totals.setdefault(mode, np.zeros(6, dtype=int))
            offset = 0 if kind == "wake" else 3
            stats[offset:offset + 3] += [int(count > 0), 1, int(not windows)]
    for key, s in totals.items():
        print(name, key, "wake", s[0], "/", s[1], "missing VAD", s[2],
              "false", s[3], "/", s[4], "missing VAD", s[5])


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("data", type=Path)
    parser.add_argument("decoder", choices=["zipformer", "weighted", "stable"])
    args = parser.parse_args()
    evaluate(args.data, args.decoder)
