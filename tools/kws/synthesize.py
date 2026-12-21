"""Generate Korean training examples locally with sherpa-onnx Supertonic 2."""
import argparse
from concurrent.futures import ProcessPoolExecutor
import hashlib
import json
from pathlib import Path
import random

import numpy as np
from scipy.signal import resample_poly
import sherpa_onnx as sherpa

SPEAKERS = {"train": [0, 1, 2, 5, 6, 7], "dev": [3, 8], "test": [4, 9]}
HARD = """
재미|재밌네|재미가|재미있어|재미난|재미나|재밌나|재밌니|재밌다|재미나네|재미나요|재미나지
재미난 일|재미나는|재미있는|재미있는 이야기|재민아|재민이|재민이는|재미야|재명아|지민아|지민이
재미 아니|재미 아이|재미 많이|제 나이|내 나이|쟤 나이|재미난 이|게임 아이|쟤는 아이|제일 많이|제니야
제니 나이|잼민이|제미나|제미니|제미나이트|제미나이야|재미나이가|재미나이 볼륨 삼십|제미나이 다음 곡|재미나이 집으로
헤이 구글|하이 빅스비|아리아|시리야|지니야|누구야|재생해|음악 재생|미디어 볼륨|소리 줄여|다음 곡|집으로 가자
"""
NORMAL = """
오늘은|안녕하세요|감사합니다|여보세요|기다려|어디야|안녕|배고파|잘 가|네|아니요|그래|아니 잠깐만|왜 그래|여기요
아 진짜|괜찮아|시간이|출발해|도착했어|이거 뭐야|뭐라고|저기요|어떡해|노래 바꿔|음악 꺼 줘|소리 키워|블루투스
다시 안내|서울역|지금이야|오늘 날씨|경로를 재탐색합니다|잠시 후 우회전입니다|좌회전|직진하세요|과속 단속 구간입니다
잠시만요|여기서 내려|신호등|저거 봐|앞에 차|끼어들기|우리 집|다 왔어|할 수 있어|오케이|주차장이 어디야|라디오
커피 마실래|시작할게|안전 운전하세요|몇 시야|충전 중|공기 좋아|이쪽이야|바람이 많이 부네|이제 가자|잘했어|같이 가
"""
EXTRA = {
    "dev": "재밌잖아|제일 나은|재미란 게|재미가 없네|재민이야|재밌는 애|재미있니|재미나이 멈춰|미나야|차가 막히네|음량 높여|통화 종료",
    "test": "재미없어|제일 나이 많은|재미있냐|재밌는 아이|재밌나요|재미나게|잼민아|재미나이 노래 틀어|재민이 차|도착 예정입니다|후진입니다|볼륨을 내려 줘",
}


def examples():
    for split, speakers in SPEAKERS.items():
        for sid in speakers:
            rng = random.Random(sid + 1201)
            for word in ("재미나이", "제미나이"):
                for suffix in ("", ".", "?", "!"):
                    for speed in (0.82, 0.93, 1.0, 1.1, 1.2):
                        yield split, sid, "wake", word + suffix, round(speed + rng.uniform(-0.025, 0.025), 3)
            for kind, texts in (("hard", HARD), ("normal", NORMAL), ("extra", EXTRA.get(split, ""))):
                for text in texts.strip().replace("\n", "|").split("|"):
                    if text:
                        yield split, sid, kind, text, round(rng.uniform(0.85, 1.16), 3)


def setup(model):
    global tts
    names = ("duration_predictor.int8.onnx", "text_encoder.int8.onnx", "vector_estimator.int8.onnx",
             "vocoder.int8.onnx", "tts.json", "unicode_indexer.bin", "voice.bin")
    config = sherpa.OfflineTtsSupertonicModelConfig(*(str(model / f) for f in names))
    tts = sherpa.OfflineTts(sherpa.OfflineTtsConfig(sherpa.OfflineTtsModelConfig(
        supertonic=config, num_threads=1)))


def generate(job):
    path, sid, text, speed = job
    if path.is_file():
        return
    gen = sherpa.GenerationConfig()
    gen.sid, gen.speed, gen.num_steps, gen.extra = sid, speed, 5, {"lang": "ko"}
    audio = tts.generate(text, gen)
    samples = resample_poly(np.asarray(audio.samples, dtype=np.float32), 16000, audio.sample_rate)
    if len(samples) < 3200 or not np.isfinite(samples).all() or np.max(np.abs(samples)) < 0.001:
        raise ValueError((sid, text, speed))
    np.save(path, samples)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("model", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--workers", type=int, default=3)
    args = parser.parse_args()
    args.out.mkdir(exist_ok=True, parents=True)
    jobs, manifest = [], []
    for split, sid, kind, text, speed in examples():
        name = hashlib.sha256(f"{sid}:{text}:{speed}".encode()).hexdigest()[:18] + ".npy"
        jobs.append((args.out / name, sid, text, speed))
        manifest.append(dict(split=split, sid=sid, kind=kind, text=text, speed=speed, file=name))
    (args.out / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=1))
    with ProcessPoolExecutor(args.workers, initializer=setup, initargs=(args.model,)) as pool:
        for i, _ in enumerate(pool.map(generate, jobs), 1):
            if i % 100 == 0 or i == len(jobs):
                print(i, "/", len(jobs), flush=True)
