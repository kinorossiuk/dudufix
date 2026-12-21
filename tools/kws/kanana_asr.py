"""Local command ASR experiment. Never execute generated text or send audio off device."""
import argparse
import csv
import importlib
import io
from pathlib import Path
import sys
import time
from zipfile import ZipFile

import torch

from audio import read_audio


class KananaAsr:
    def __init__(self, model):
        # Use only a reviewed, local Kakao checkout. The model imports its Python modules.
        folder = model.resolve()
        sys.path.insert(0, str(folder.parent))
        processor = importlib.import_module(folder.name + ".processing").Kanana2OProcessor
        architecture = importlib.import_module(folder.name + ".modeling").Kanana2OForConditionalGeneration
        self.proc = processor.from_pretrained(folder, local_files_only=True)
        self.model = architecture.from_pretrained(folder, dtype=torch.float32, local_files_only=True).eval()
        messages = [{"role": "user", "content": [
            {"type": "audio"}, {"type": "text", "text": "Recognize the speech and give me the transcription."}
        ]}]
        self.template = self.proc.tokenizer.apply_chat_template(
            messages, chat_template=self.proc.chat_template,
            tokenize=False, add_generation_prompt=True, thinking_mode="no_think")

    @torch.inference_mode()
    def transcribe(self, samples):
        if not len(samples):
            return ""
        inputs = self.proc(text=self.template, audio=samples, return_tensors="pt")
        output = self.model(**inputs, use_cache=True, logits_to_keep=1)
        tokens = []
        for _ in range(30):
            token = output.logits[0, -1].argmax().item()
            if token == self.proc.tokenizer.eos_token_id:
                return self.proc.tokenizer.decode(tokens, skip_special_tokens=True).strip()
            tokens.append(token)
            output = self.model(input_ids=torch.tensor([[token]]), past_key_values=output.past_key_values,
                                use_cache=True, logits_to_keep=1)
        return ""  # Never act on a truncated request.


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("model", type=Path)
    parser.add_argument("benchmark", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    torch.set_num_threads(4)
    asr = KananaAsr(args.model)
    with ZipFile(args.benchmark) as bench, args.output.open("w") as out:
        rows = csv.reader(io.StringIO(bench.read("commands.csv").decode("utf-8-sig")))
        next(rows)
        writer = csv.writer(out)
        writer.writerow(["file", "group", "expected", "zipformer", "transcript", "milliseconds"])
        for row in rows:
            samples = read_audio(bench.read(row[0]))
            start = time.perf_counter()
            text = asr.transcribe(samples)
            writer.writerow([row[0], row[1], row[4], row[6], text, round(1000 * (time.perf_counter() - start))])
            out.flush()
