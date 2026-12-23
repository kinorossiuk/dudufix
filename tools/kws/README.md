# 재미나이 호출어 모델

Dudufix는 마이크에서 16 kHz 모노 PCM을 32 ms씩 받는다. [JaemiKws](../../app/src/kwsTrial/java/com/dudufix/cockpit/domain/voice/JaemiKws.kt)가 최근 1.472초에서 40개 Mel 대역의 에너지를 구한다. 128 ms 간격으로 4층 시간축 합성곱 신경망을 실행한다. 두 번 연속 감지하고 256 ms를 더 기다린 뒤 최근 416 ms의 말소리 대역 최대 에너지가 구간 최대값의 12% 미만인지 확인한다. 말이 이어지는 중에 호출되는 경우를 줄이기 위한 조건이다.

- 두 점수가 모두 모델에 저장된 기준 2.75 이상이면 바로 호출한다. 점수는 확률로 변환하기 전 값이다.
- 두 점수가 모두 −3 이상인 약한 후보는 최근 최대 1.92초만 한국어 Zipformer로 다시 확인한다. 재확인은 2.048초에 한 번으로 제한한다. 호출어를 가중한 스트림에서 ‘재미나이’나 ‘제미나이’ 단독 발화로 인식해야 한다.
- [KoreanVoiceRecognizer](../../app/src/main/java/com/dudufix/cockpit/domain/voice/KoreanVoiceRecognizer.kt)는 안내음이 끝나면 마이크에 남은 소리를 비우고 새로운 녹음에서 한 번만 명령을 받는다. 최대 8초간 기다리며 명령 인식 스트림에는 호출어 가중치를 적용하지 않는다. 수동 마이크는 기존 greedy 방식이다. 모델과 음성 처리는 기기 안에서 실행한다.
- 마이크 신호가 끊기거나 대기를 다시 시작하면 감지 이력을 비운다. 차량의 원음은 학습에 쓰지 않았고 앱에서 저장하거나 업로드하지 않는다.

## 2026년 12월 21일 로컬 평가

첫 모델을 평가한 뒤 연속 감지와 재확인 방법을 조정할 때도 같은 평가 자료를 참고했다. 아래 수치는 개발 중 재생 시험 결과다. 실차 주행이나 사람의 호출 성공률을 추정할 수 없다.

[Supertonic 2](https://huggingface.co/Supertone/supertonic-2)의 합성 화자 10명 중 6명으로 학습했고, 2명으로 모델을 고르고 다른 2명으로 비교했다. 조건당 호출 80개는 재미나이와 제미나이 각 40개다. 비호출 256개에는 발음이 유사한 말과 명령을 붙인 문장이 포함된다. 동일 원음을 여러 소음 조건에서 반복해 사용했다. 수치는 각 녹음에서 한 번 이상 수락한 개수다.

| 조건 | 기존 호출 / 80 | KWS 단독 / 80 | 재확인 포함 / 80 | 기존 오호출 / 256 | 재확인 포함 오호출 / 256 |
|---|---:|---:|---:|---:|---:|
| 조용함 | 47 | 66 | 76 | 0 | 4 |
| 차량 10 dB | 50 | 69 | 76 | 1 | 3 |
| 차량 5 dB | 56 | 68 | 76 | 1 | 3 |
| 백색소음 10 dB | 21 | 53 | 64 | 1 | 2 |
| 노래 10 dB | 20 | 55 | 68 | 0 | 2 |

차량 소음은 [DEMAND TCAR](https://zenodo.org/records/1227121) 1번 채널에서 가져왔다. 신호 대 잡음비는 여백을 추가하기 전 합성 음성의 RMS 기준이다. 5 dB 차량 조건에서 ‘재미나이’는 38/40회 감지했다. 오호출은 ‘제니 나이’, ‘재미나이 볼륨 삼십’, ‘재미나이 노래 틀어’였다. 호출 판정만 측정했고 차량 제어는 실행하지 않았다.

- 같은 비교에서 호출어 가중치만 적용한 Zipformer는 차량 5 dB에서 75/80회, 노래 10 dB에서 26/80회 감지했다. 오호출은 각각 2/256회, 0/256회였다. 노래 조건에서 기존 VAD가 46/80개 호출을 자르지 못했다.
- 별도 [MMS 한국어 TTS](https://huggingface.co/facebook/mms-tts-kor) 한 목소리는 조용할 때 기존 1/40회, 변경 후 21/40회였다. 차량 5 dB에서 1/40회에서 19/40회로 바뀌었다. 변경 후 비호출은 각각 0/140회였다. 새 목소리와 실제 발음에 대한 일반화가 남은 과제다.
- [FLEURS 한국어](https://huggingface.co/datasets/google/fleurs) 평가용 낭독 4,805초, 차량음 300초, 노래 133초를 따로 이어서 재생했다. 약한 후보 28개를 확인했고 오호출은 없었다. 장시간 오호출 빈도를 보장하지 않는다.
- Kotlin 감지기의 첫 직접 감지 시점과 PyTorch 계산을 2,580개 조건과 연속 음원 3개에서 대조했다. 불일치가 없었다. 재확인은 Kotlin이 추출한 실제 PCM을 Linux sherpa-onnx 2.0.3으로 처리했다. FYT 7862S의 마이크, 안내음, 지연, 전력 및 실제 명령 실행은 확인하지 못했다.
- [Kanana-2-o 1.3B](https://huggingface.co/kakaocorp/kanana-2-o-1.3b)는 PC에서 받아쓰기 후 앱 파서를 적용했다. 기본 명령은 21/24개, 일상 표현은 0/48개가 맞았다. 거부 대상 중 1/48개는 ‘볼륨 백오’를 100으로 전사해 실행 가능한 값이 됐다. 기존 Zipformer 역시 같은 원문의 다른 합성음에서 이 오류를 보였다. 시험 APK에는 Kanana를 넣지 않았다.

## 학습과 재생

저장소 루트에서 Python 3.12와 별도 가상 환경을 사용한다. 이번 실행은 CPU용 torch 2.14.0, numpy 2.5.5, scipy 1.18.1, soundfile 0.14.0, sherpa-onnx 2.0.3을 썼다. 같은 합성기 설정도 생성할 때마다 파형이 달라질 수 있다. 이번 실행의 합성음과 manifest는 로컬 dist/voice-kws-2026-12-21/supertonic-1608.zip에 보관했다.

작업용 폴더를 지정하고 다음 자료를 준비한다. 원음은 APK와 Git에 포함하지 않는다. 단위 테스트용 합성 음성 4개는 app/src/testKwsTrial/resources/kws에 있다.

| 파일 | 출처와 용도 |
|---|---|
| Supertonic 모델 폴더 | [sherpa-onnx 한국어 지원 int8 배포본](https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/sherpa-onnx-supertonic-tts-int8-2026-03-06.tar.bz2)을 풀어 TTS 변수로 지정 |
| fleurs-ko-dev.tar.gz | [Google FLEURS dev](https://huggingface.co/datasets/google/fleurs/tree/main/data/ko_kr/audio) 음성 조각을 학습에 사용 |
| fleurs-ko-test.tar.gz | 같은 자료의 test 원음으로 연속 오호출 검사 |
| TCAR_16k.zip | DEMAND TCAR 평가 전용 |
| Kevin_MacLeod_-_Vibe_Ace.ogg | [librosa 예제](https://librosa.org/doc/latest/recordings.html) 중 Kevin MacLeod의 Vibe Ace를 학습 배경음으로 사용 |
| dev.ogg | 같은 예제 중 Kevin MacLeod의 Dance of the Sugar Plum Fairy로 개발 평가 |
| Karissa_Hobbs_-_Lets_Go_Fishin.ogg | 같은 예제 중 Karissa Hobbs의 Let’s Go Fishin’으로 별도 평가 |

세 음원은 [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/)이며 평가 조건에 맞게 리샘플링하고 일부 구간을 음성과 혼합했다. FLEURS는 [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)이다.

```bash
python tools/kws/synthesize.py "$TTS" "$DATA/speech"
python tools/kws/augment.py "$DATA"
python tools/kws/train.py "$DATA"
python tools/kws/cases.py "$DATA" test
python tools/kws/evaluate.py "$DATA" zipformer
python tools/kws/evaluate.py "$DATA" weighted
```

학습용 936개를 속도, 잔향, 배경음 등으로 증강한 뒤 비호출 음원까지 더해 23,672개로 학습했다. 개발 세트에서 오호출 1회에 누락 5회와 같은 비용을 부여했다. 42회 학습 중 11회차를 채택했다. 새 모델은 DATA 폴더의 jaemi.kws에 저장한다. 앱에 반영하기 전에 아래 절차로 재생 시험을 하고 기존 모델과 비교한다.

```bash
voice=app/src/main/java/com/dudufix/cockpit/domain/voice
trial=app/src/kwsTrial/java/com/dudufix/cockpit/domain/voice
kotlinc "$trial/JaemiKws.kt" "$voice/WakeDecision.kt" "$voice/VoiceAudioHistory.kt" tools/kws/Replay.kt -include-runtime -d "$DATA/replay.jar"
for split in test continuous; do
    python tools/kws/replay.py "$DATA" "$split"
    java -jar "$DATA/replay.jar" "$DATA/jaemi.kws" "$DATA/$split.pending" < "$DATA/$split.pcm" > "$DATA/$split-hits.csv"
    python tools/kws/replay.py "$DATA" "$split" --report
    python tools/kws/streaming.py "$DATA" "$split"
done
./gradlew --offline testKwsTrialUnitTest lintKwsTrial assembleRelease assembleKwsTrial
python3 scripts/stage-editions.py
```

모델은 `app/src/kwsTrial/assets/voice/jaemi.kws`에 둔다. 1.1.4부터 Stable과 Voice는 같은 패키지(`com.dudufix.cockpit`)와 빌드 번호를 사용한다. **Dudufix 설정 → 앱·권한 → 앱 업데이트**에서 **Voice로 전환** 또는 **Stable로 전환**을 누른다. Voice의 OTA 주소는 `version-voice-swap.json`이다.

구형 별도 앱(`com.dudufix.cockpit.voice`)이 있으면 그 앱의 호출 대기를 끈다. 정차 상태에서 PIP와 HUD를 켜고 호출 후 안내음, 명령 한 번, 대기 복귀와 절전 후 재개를 확인한다. [자동 호출 이력](../../README.md#voice-자동-호출-이력)은 Voice에서 수집하고 구형 앱의 이력은 `--legacy`로 구분한다.
