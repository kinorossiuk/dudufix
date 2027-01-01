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
두두|두두픽스|두두 픽스|두두픽스 실행|두두픽스 설정|픽스 실행|픽스 켜 줘|픽스 해 줘|픽스 좀 해
픽스가|픽스는|픽스를|픽스요|픽스해|픽스야 볼륨 삼십|픽스야 다음 곡|픽스야 집으로|픽스야 픽스야
픽스야말로|픽스에|픽스하고|픽스돼|고정해|서비스야|버스야|택시야|믹스야|럭스야|박스야|엑스야|포커스야|오피스야
피자야|픽시야|키스야|빅스비|빅스비야|빅스|피스|피스야|픽업이야|택시|주파수야|실수야|티맵이야|플렉스야
재미나이|제미나이|헤이 구글|하이 빅스비|아리아|시리야|지니야|누구야|재생해|음악 재생|미디어 볼륨|소리 줄여|다음 곡|집으로 가자
"""
# Keep the old examples reproducible. New short words and confusables use their own RNG.
SHORT_CASES = """
픽|픽!|픽시|피크|피스|피쓰|픽쑤리|피엑스|빅스|빅스비 켜 줘|빅스야|엑스|믹스|택스|식스|픽셀|픽사|픽서|픽업
두두 픽스야|두두픽스야|듀듀 픽스|듣고 있어|픽스 픽스|픽스 다음 곡|픽스 미디어 볼륨|픽스 집으로|픽스 볼륨 삼십|픽스야 음악 재생|픽스 말고|픽스입니다
"""
NORMAL = """
오늘은|안녕하세요|감사합니다|여보세요|기다려|어디야|안녕|배고파|잘 가|네|아니요|그래|아니 잠깐만|왜 그래|여기요
아 진짜|괜찮아|시간이|출발해|도착했어|이거 뭐야|뭐라고|저기요|어떡해|노래 바꿔|음악 꺼 줘|소리 키워|블루투스
다시 안내|서울역|지금이야|오늘 날씨|경로를 재탐색합니다|잠시 후 우회전입니다|좌회전|직진하세요|과속 단속 구간입니다
잠시만요|여기서 내려|신호등|저거 봐|앞에 차|끼어들기|우리 집|다 왔어|할 수 있어|오케이|주차장이 어디야|라디오
커피 마실래|시작할게|안전 운전하세요|몇 시야|충전 중|공기 좋아|이쪽이야|바람이 많이 부네|이제 가자|잘했어|같이 가
"""
EXTRA = {
    "dev": "두두픽스 업데이트|이건 픽스|택시 타자|맥스야|패스야|필수야|픽스할게|픽스야 멈춰|미나야|차가 막히네|음량 높여|통화 종료",
    "test": "두두픽스 설정 열어 줘|여기서 픽스|티박스야|버스 타자|비슷해|파스타|피크야|픽스야 노래 틀어|픽스됐어|도착 예정입니다|후진입니다|볼륨을 내려 줘",
}


# Common Korean transcriptions of the two wake words. Keep these out of the
# negative corpus. Hold out the same speakers at all speeds and for all aliases.
VARIANTS = ("빅스", "빅스야", "빅쓰", "빅쓰야", "피스", "피스야", "피쓰", "피쓰야", "믹스야")


def _examples():
    for split, speakers in SPEAKERS.items():
        for sid in speakers:
            rng = random.Random(sid + 1201)
            for word in ("픽스야", "픽쓰야"):
                for suffix in ("", ".", "?", "!"):
                    for speed in (0.82, 0.93, 1.0, 1.1, 1.2):
                        yield split, sid, "wake", word + suffix, round(speed + rng.uniform(-0.025, 0.025), 3)
            # Advance past the two former short-word negatives in the 2026-12-27 corpus.
            rng.random()
            rng.random()
            for kind, texts in (("hard", HARD), ("normal", NORMAL), ("extra", EXTRA.get(split, ""))):
                for text in texts.strip().replace("\n", "|").split("|"):
                    if text:
                        yield split, sid, kind, text, round(rng.uniform(0.85, 1.16), 3)
            short_rng = random.Random(9531 + sid)
            for word in ("픽스", "픽쓰"):
                for suffix in ("", ".", "?", "!"):
                    for speed in (.78, .9, 1., 1.1, 1.22):
                        yield split, sid, "wake", word + suffix, round(speed + short_rng.uniform(-.025, .025), 3)
            for text in SHORT_CASES.strip().replace("\n", "|").split("|"):
                if text:
                    yield split, sid, "hard", text, round(short_rng.uniform(.83, 1.18), 3)

            if split == "train":
                for word in ("픽스", "픽쓰", "픽스야", "픽쓰야"):
                    for speed in (.87, 1.05, 1.23, 1.37):
                        yield split, sid, "wake", word, round(speed + short_rng.uniform(-.03, .03), 3)
                for text in ("두두픽스", "두두 픽스야", "두두 픽스", "두두픽스야", "듀듀 픽스",
                             "픽스요", "픽시", "픽사", "픽셀", "픽업", "믹스", "빅스", "빅스야", "피스야",
                             "픽스야말로", "엑스", "여기 픽스", "픽스 볼륨", "픽스야 재생", "픽스 다음 노래"):
                    for speed in (.86, 1., 1.17):
                        yield split, sid, "hard", text, round(speed + short_rng.uniform(-.035, .035), 3)
            variant_rng = random.Random(20816 + sid)
            for text in VARIANTS:
                for speed in ((.89, 1., 1.13) if split == "train" else (1.,)):
                    yield split, sid, "wake", text, round(speed + variant_rng.uniform(-.03, .03), 3)
            if split == "train":
                for text in ("믹스 커피", "두두 픽스 설정", "빅스비야", "빅스비", "피자", "피스톤", "서비스", "픽스해 줘",
                             "택시야", "픽스해", "픽스에", "픽스가", "픽스됐어", "픽스야 음악", "픽스야말로", "피씨", "필수"):
                    yield split, sid, "hard", text, round(variant_rng.uniform(.85, 1.18), 3)


def examples():
    for split, sid, kind, text, speed in _examples():
        yield split, sid, "wake" if text in VARIANTS else kind, text, speed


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
    # Short prompts can yield a silent take. Never train on one or cache it as a valid example.
    for _ in range(5):
        audio = tts.generate(text, gen)
        samples = resample_poly(np.asarray(audio.samples, dtype=np.float32), 16000, audio.sample_rate)
        if len(samples) >= 3200 and np.isfinite(samples).all() and np.max(np.abs(samples)) >= 0.001:
            np.save(path, samples)
            return
    raise ValueError((sid, text, speed))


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
