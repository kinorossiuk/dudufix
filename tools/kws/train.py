"""Train a temporal convolutional wake-word classifier and fold BN for Android."""
import argparse
from pathlib import Path
import struct

import numpy as np
import torch
from torch import nn
from torch.nn.utils.fusion import fuse_conv_bn_eval

from audio import BANDS
from streaming import development


class Kws(nn.Module):
    def __init__(self):
        super().__init__()
        channels = [BANDS, 48, 64, 64, 64]
        self.layers = nn.ModuleList([
            nn.Sequential(nn.Conv1d(c, out, 5, stride=2, padding=2, bias=False),
                          nn.BatchNorm1d(out), nn.ReLU(), nn.Dropout1d(.10))
            for c, out in zip(channels, channels[1:])
        ])
        self.output = nn.Linear(128, 1)

    def forward(self, x):
        x = x.transpose(1, 2)
        for layer in self.layers:
            x = layer(x)
        return self.output(torch.cat([x.mean(2), x.amax(2)], 1)).flatten()

    @torch.no_grad()
    def export(self, path, threshold):
        with path.open("wb") as f:
            f.write(struct.pack("<4sf", b"JMK1", threshold))
            for layer in self.layers:
                conv = fuse_conv_bn_eval(layer[0], layer[1])
                conv.weight.detach().permute(0, 2, 1).numpy().astype("<f4").tofile(f)
                conv.bias.detach().numpy().astype("<f4").tofile(f)
            self.output.weight.detach().numpy().astype("<f4").tofile(f)
            self.output.bias.detach().numpy().astype("<f4").tofile(f)


@torch.no_grad()
def assess(model, x, owner, y):
    logits = np.full(len(y), -np.inf)
    scores = torch.cat([model(batch) for batch in x.split(256)]).numpy()
    np.maximum.at(logits, owner, scores.reshape(-1, 2).min(1))
    # One false wake costs as much as five missed calls in this challenge set.
    return min((fn + 5 * fp, fp, fn, threshold)
               for threshold in np.arange(1., 12.01, .25)
               for fn in [int(np.sum(logits[y] < threshold))]
               for fp in [int(np.sum(logits[~y] >= threshold))])


def train(args):
    torch.set_num_threads(4)
    torch.manual_seed(args.seed)
    data = np.load(args.data / "train.npz")
    x, y = torch.from_numpy(data["x"]), torch.from_numpy(data["y"])
    dev = development(args.data)
    model = Kws()
    optimizer = torch.optim.AdamW(model.parameters(), lr=.003)
    schedule = torch.optim.lr_scheduler.CosineAnnealingLR(optimizer, args.epochs, eta_min=.0001)
    loss = nn.BCEWithLogitsLoss(pos_weight=torch.tensor(2.0))
    best = (float("inf"),)
    print("train / dev / dev positives", len(y), len(dev[2]), dev[2].sum(), flush=True)
    for epoch in range(1, args.epochs + 1):
        model.train()
        for batch in torch.randperm(len(y)).split(128):
            inputs = x[batch]
            freq = torch.arange(BANDS) - torch.randint(-4, BANDS, (len(batch), 1))
            inputs.masked_fill_(((freq >= 0) & (freq < 4)).unsqueeze(1), 0.)
            inputs *= torch.rand(len(batch), 1, 1) * .5 + .75
            optimizer.zero_grad(set_to_none=True)
            error = loss(model(inputs), y[batch])
            error.backward()
            optimizer.step()
        schedule.step()
        model.eval()
        result = assess(model, *dev)
        if result[:3] < best[:3]:
            best = result
            torch.save({"weights": model.state_dict(), "threshold": float(best[3]),
                        "epoch": epoch}, args.data / "best.pt")
            model.export(args.data / "jaemi.kws", best[3])
        print(epoch, "dev cost / FP / FN / threshold", *result, "best", best[0], flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("data", type=Path)
    parser.add_argument("--epochs", type=int, default=42)
    parser.add_argument("--seed", type=int, default=119)
    train(parser.parse_args())
