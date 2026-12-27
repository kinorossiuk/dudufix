# “픽스야” 호출어 시험

[Voice의 호출어 감지기](../../app/src/kwsTrial/java/com/dudufix/cockpit/domain/voice/WakeWordDetector.kt)는 16 kHz 모노 입력을 32 ms씩 읽는다. 최근 1.472초를 40개 Mel 대역으로 변환한 뒤 128 ms마다 4층 시간축 합성곱 모델로 점수를 구한다. 두 번 연속 감지하고 256 ms 더 기다린다. 최근 416 ms의 말소리 대역 최대 에너지가 전체 구간 최대값의 12% 미만일 때만 후보로 삼는다.

- 두 점수가 모두 모델에 저장된 기준 `5.5` 이상이면 즉시 호출한다. 점수는 확률로 변환하기 전 값이다.
- 두 점수가 모두 `-3` 이상인 약한 후보는 최근 최대 1.92초를 한국어 Zipformer로 다시 확인한다. 재확인은 2.048초에 한 번으로 제한한다. “픽스야”와 발음이 같은 “픽쓰야” 표기만 단독 호출로 허용한다. “픽스”, “두두픽스”, “재미나이”는 비호출 예시에 포함된다.
- [음성 인식기](../../app/src/main/java/com/dudufix/cockpit/domain/voice/KoreanVoiceRecognizer.kt)는 호출을 확정한 뒤에만 입력을 안내한다. 안내음이 끝나면 마이크 버퍼를 비우고 새로 녹음한 명령 한 건만 실행한다. 호출어에 붙여 말한 명령은 그대로 실행되지 않는다. 입력 제한은 8초다.
- Voice의 명령 인식은 기기 안에서 음악과 음량 관련 표현 8개의 가중치를 높인다. 숫자와 목적지에는 가중치를 추가하지 않는다. Stable과 수동 마이크는 기존 greedy 인식기를 사용한다. 마이크 신호가 차단되거나 호출 대기를 다시 시작하면 감지 이력을 비운다.
- [자동 호출 기록](../../README.md#voice-자동-호출-이력)은 Voice에만 남는다. 시간, 감지 점수, 안내음 상태, 명령 종류와 결과로 마지막 호출과 자주 쓰는 명령을 표시한다. 차량의 녹음이나 인식한 문장을 저장하거나 학습에 쓰지 않는다.

## 2026년 12월 27일 로컬 평가

[Supertonic 2](https://huggingface.co/Supertone/supertonic-2) 합성 화자 10명 중 6명으로 학습하고 2명으로 모델을 선택했다. 아래 표는 나머지 2명의 같은 발화를 소음 조건별로 재생한 결과다. 조건마다 호출 80개와 비호출 268개를 한 번씩 세었다. 개발 중 후보 모델 비교에 사용한 수치이며 실제 운전자의 성공률을 예측할 수 없다.

| 조건 | Stable 호출 / 80 | Voice 호출 / 80 | Stable 오호출 / 268 | Voice 오호출 / 268 |
|---|---:|---:|---:|---:|
| 조용함 | 65 | 79 | 1 | 3 |
| 차량 10 dB | 62 | 79 | 1 | 3 |
| 차량 5 dB | 60 | 79 | 1 | 3 |
| 백색소음 10 dB | 61 | 78 | 0 | 6 |
| 송풍기 10 dB | 52 | 79 | 1 | 5 |

차량 소음은 [DEMAND TCAR](https://zenodo.org/records/1227121) 1번 채널을 평가에만 사용했다. 신호 대 잡음비는 여백을 추가하기 전 합성 음성의 RMS 기준이다. 백색소음과 송풍기 소음은 코드로 생성했다. 비호출 예시에는 발음이 비슷한 말뿐 아니라 “픽스야 다음 곡”처럼 명령을 붙인 경우도 있다. 오호출은 듣기 상태에 들어간 횟수이며 차량 제어나 앱 실행을 시험하지 않았다.

- 조용한 환경과 차량 소음 두 조건에서 각각 “픽스야” 40개를 모두 감지했다. 나머지 “픽쓰야”는 각각 39개를 감지했다. 이 세 조건에서 오호출 세 건은 “픽스야 픽스야”, “픽스야 노래 틀어”, “픽스야 다음 곡”이다. 백색소음에서는 “오피스야”, “픽시야”, “피스야”에도 반응했다.
- 한국어 낭독 4,804.896초, 차량 소음 300초와 송풍기 소음 60초를 각각 이어서 재생했다. 재확인 5회, 오호출 0회였다. 이 결과로 주행 중 오호출 빈도를 추정할 수 없다.
- 별도 [MMS 한국어 TTS](https://huggingface.co/facebook/mms-tts-kor) 한 목소리는 조용한 환경 13/40회, 차량 10 dB 12/40회, 5 dB 13/40회로 낮았다. 비호출은 세 조건 각각 0/146회였다. 빠른 합성 발화를 추가한 후보는 일부 목소리에 더 잘 반응했지만 차량 소음에서 “픽스”만으로도 호출돼 채택하지 않았다.
- 호출어와 별개로 8개 합성 목소리로 명령과 거부 예시 640개를 시험했다. 명령 입력의 무음 기준을 1.8초에서 0.904초로 32 ms 단위 28개만큼 줄여도 이 시험의 발화 구간과 전사문 640개는 같았다. “미디어 볼륨”, “음악 재생”, “일시정지”, “다음 곡”, “집으로 길 찾기”는 각각 8/8회, “볼륨 삼십”은 5/8회 맞았다. 긴 표현 “볼륨을 삼십으로 맞춰 줘”가 35로 잘못 인식된 경우가 한 번 있어 숫자 확인이 필요하다.

Kotlin 감지기와 PyTorch 계산을 개발 1,740개, 비교 1,740개, 별도 합성기 930개와 연속 입력 3개에서 대조했다. 첫 직접 감지 시점은 모두 일치했다. 재확인은 Kotlin이 잘라 낸 PCM을 Linux sherpa-onnx로 처리했다.

## 학습과 재생

저장소 루트에서 별도의 Python 3.12 가상 환경을 사용한다. 이번 실행은 CPU용 torch 2.14.0, numpy 2.5.5, scipy 1.18.1, soundfile 0.14.0, sherpa-onnx 2.0.3을 썼다. 같은 합성기 설정에서도 파형이 달라질 수 있다. 합성음과 명세는 로컬 `dist/voice-kws-2026-12-27/supertonic-1668.zip`에 보관했다.

`DATA`는 작업 폴더, `TTS`는 [한국어 지원 Supertonic 2 int8 배포본](https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/sherpa-onnx-supertonic-tts-int8-2026-03-06.tar.bz2)을 푼 폴더다. 작업 폴더에 [FLEURS 한국어](https://huggingface.co/datasets/google/fleurs/tree/main/data/ko_kr/audio)의 dev 파일을 `fleurs-ko-dev.tar.gz`, test 파일을 `fleurs-ko-test.tar.gz`로 놓고 `TCAR_16k.zip`을 추가한다. FLEURS의 dev 조각은 학습용 배경과 비호출 예시로, test는 연속 평가에만 쓴다.

```bash
python tools/kws/synthesize.py "$TTS" "$DATA/speech"
python tools/kws/augment.py "$DATA"
python tools/kws/train.py "$DATA"
python tools/kws/cases.py "$DATA" test
python tools/kws/evaluate.py "$DATA" zipformer
python tools/kws/evaluate.py "$DATA" weighted
```

학습용 972개에 속도, 잔향, 배경음 등을 적용하고 비호출 음원을 더해 24,464개를 학습했다. 개발 세트에서 오호출 1회에 누락 5회와 같은 비용을 부여해 42회 중 37회차를 선택했다. 위의 `zipformer`는 Stable 비교용이며 `weighted`는 호출어 가중치만 적용하는 비교 실험이다. 다음 단계에서 Voice의 전용 모델과 재확인 절차를 함께 평가한다.

```bash
voice=app/src/main/java/com/dudufix/cockpit/domain/voice
trial=app/src/kwsTrial/java/com/dudufix/cockpit/domain/voice
kotlinc "$trial/WakeWordDetector.kt" "$voice/WakeDecision.kt" "$voice/VoiceAudioHistory.kt" tools/kws/Replay.kt -include-runtime -d "$DATA/replay.jar"
for split in dev test continuous; do
    python tools/kws/replay.py "$DATA" "$split"
    java -jar "$DATA/replay.jar" "$DATA/fixya.kws" "$DATA/$split.pending" < "$DATA/$split.pcm" > "$DATA/$split-hits.csv"
    python tools/kws/replay.py "$DATA" "$split" --report
    python tools/kws/streaming.py "$DATA" "$split"
done
```

배포 모델은 `app/src/kwsTrial/assets/voice/fixya.kws`에 둔다. `app/src/testKwsTrial/resources/kws`에는 정상 호출, 재확인 후보, 비슷한 단어, 이어 말하기, 줄임말, 앱 이름, 이전 호출어를 시험하는 합성 PCM 7개가 있다. 단위 테스트용 음성은 설치 APK에 넣지 않는다.

```bash
./gradlew --offline testKwsTrialUnitTest lintKwsTrial assembleRelease assembleKwsTrial assemblePipMigration
python3 scripts/stage-editions.py
```

[한 앱에서 Stable과 Voice 전환](../../README.md#stable과-voice-전환하기) 후 정차 상태에서 PIP와 HUD를 켜고 호출 표시, 안내음 두 번, 명령 한 번, 음악 복귀, 화면 절전 후 재개를 확인한다. 구형 별도 음성 앱이 있으면 그 앱의 호출 대기는 먼저 끈다.
