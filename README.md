# Dudufix Cockpit (FYT 7862S / DUDU OS 260210 대응 독립 실행 앱)

FYT 7862S 안드로이드 올인원(DUDU OS 260210 펌웨어 포함)에서 업데이트 중단과 무관하게 **듀얼 PIP 분할 실행(좌: 유튜브 뮤직 / 우: 네이버지도)** 과 **우측 상단 실시간 HUD(현재 시간, 날씨 온도, DUDU OBD 수온)** 를 사용할 수 있도록 새로 개발한 Android 앱입니다.

## 주요 기능

1. **듀얼 앱 PIP / 분할 실행 (`좌: YouTube Music`, `우: 네이버지도`)**
   - 앱 아이콘을 누르면 기본 자유창 모드에서 유튜브 뮤직과 네이버지도를 상단 메뉴 아래에 바로 배치합니다. 접근성 서비스가 실제 창 배치를 확인하며, 배치에 실패하면 오류와 재시도 버튼을 표시합니다.
   - 설정에서 Android 시스템 분할을 선택할 수 있습니다. 이 모드의 실제 비율은 Android 분할선으로 조절합니다.
2. **우측 상단 상시 플로팅 HUD (`DudufixHudOverlayService`)**
   - 분할 실행된 유튜브 뮤직 + 네이버지도 화면 위 우측 상단에 항상 고정 표시됩니다.
   - **현재 시간**: 24시간/12시간 선택 가능, 고정폭 숫자(`tnum`)
   - **날씨 및 기온**: GPS/네트워크 위치(지하주차장 등 미수신 시 한국 주요 도시 대체 + 오프라인 캐시) 기반 Open-Meteo 실시간 날씨
   - **DUDU OBD 냉각수 온도(PID `0105`)**: BLE GATT UART와 클래식 ELM327 RFCOMM SPP를 지원합니다. 수온은 차종 공통 과열 판정 없이 측정값을 표시하며, 응답이 10초 동안 없으면 `--°C`로 표시합니다. 테스트 값에는 `테스트`를 붙입니다.
   - **OBD 입력 전압(`AT RV`)**: 어댑터가 측정한 입력 전압을 HUD에 표시합니다. 전압 응답을 받지 못하면 `-- V`로 표시합니다.
3. **미등(ILL+) 연동 자동 야간모드 ([HeadlightNightMonitor.kt](app/src/main/java/com/dudufix/cockpit/service/HeadlightNightMonitor.kt))**
   - DUDU OS의 `차량 라이트 스위치(UI_MODE_NIGHT)` 신호와 FYT MCU 미등 밝기 감쇠(`SCREEN_BRIGHTNESS <= 115`)를 동시에 감시해 콕핏과 우측 상단 HUD를 주간/야간으로 자동 전환합니다.
   - `간편 설정 → 날씨·야간 모드 → 네이버지도 야간모드 연동`을 켜면 FYT 미등 밝기 감지에 따라 Android 테마를 전환합니다. 네이버지도는 화면 테마에서 기기 설정을 따르도록 선택하세요. 적용 여부는 `테스트 설정 → 미등·야간 테스트`에서 확인할 수 있습니다.
   - 야간 눈부심을 줄이는 선택형 반투명 감광 디머(15% / 30%)를 포함합니다.
4. **OBD 고장코드 조회·소거**
   - `테스트 설정 → OBD 고장코드 진단`에서 차량에 저장된 표준 OBD 고장코드를 조회합니다. 소거를 확인하면 차량에 요청을 보내고 응답을 받은 뒤 남은 코드를 다시 확인합니다.

## FYT 7862S 기기 설치 및 초기 설정 순서

1. **APK 설치**:
   - USB 메모리 또는 ADB로 `dist/dudufix-fyt7862s.apk`를 기기에 설치합니다.
   - `adb install -r dist/dudufix-fyt7862s.apk`
2. **필수 권한 허용**:
   - 앱 목록의 `Dudufix 설정` 또는 PIP 상단의 `설정`을 엽니다. 간편 설정에서 PIP와 OBD를 조작하고, `테스트 설정 → 기기 권한·복구`에서 접근성, 블루투스와 위치 권한을 확인합니다.
   - 안드로이드 **설정 > 접근성 > Dudufix 듀얼 PIP 분할 실행 서비스**를 활성화하면 원터치 듀얼 실행이 동작합니다.
   - 좌측 유튜브 뮤직 곡 제목/재생 제어를 쓰려면 **알림 접근 허용(Dudufix 미디어 세션 연동)**을 활성화하세요.
3. **FYT 슬립/재부팅 시 접근성 초기화 방지 (ADB 1회 권한 부여 권장)**:
   - FYT 7862S 펌웨어는 절전 진입 시 앱을 강제 종료하면서 접근성 스위치를 끄는 경우가 있습니다.
   - PC 또는 무선 ADB로 [grant-fyt-permissions.sh](scripts/grant-fyt-permissions.sh)를 1회 실행하거나 아래 명령어로 `WRITE_SECURE_SETTINGS` 권한을 주면, 절전 복귀 및 부팅마다 앱이 스스로 접근성을 다시 복구합니다.
   - `adb shell pm grant com.dudufix.cockpit android.permission.WRITE_SECURE_SETTINGS`
   - `adb shell dumpsys deviceidle whitelist +com.dudufix.cockpit`
   - 자유창을 처음 켰다면 헤드유닛을 완전히 재부팅한 뒤 듀얼 PIP를 실행하세요. 위 두 명령으로 권한만 부여한 경우 Dudufix가 듀얼 PIP를 처음 실행할 때 자유창을 켜고 재부팅을 안내합니다.
4. **DUDU OBD 수온 단독 연동 주의사항**:
   - DUDU OS 기본 설정(`설정 > 기기 연결 > OBD`)이 BLE OBD 동글을 점유하고 있으면 외부 앱에서 동시에 접속할 수 없습니다.
   - DUDU 기본 OBD 연결을 해제한 뒤, Dudufix 앱 안의 `DUDU OBD 검색`에서 동글을 선택해 연결하세요.

## 빌드 및 검증

- 릴리스 APK 빌드 및 검증: `./gradlew testDebugUnitTest lintDebug assembleRelease`
- 생성 경로: `app/build/outputs/apk/release/app-release.apk`
- 배포 아티팩트: `dist/dudufix-fyt7862s.apk` (`dist/dudufix-fyt7862s-1.0.5.apk`), `dist/version.json`
- 웹 UI/토큰 시뮬레이터: `preview/index.html`

## 앱 내 OTA 업데이트

- 1.0.5 버전부터 `설정 -> OTA 업데이트`에서 `version.json` 매니페스트 또는 직접 지정 `.apk` 주소를 입력해 새 버전을 확인하고 내려받아 바로 설치할 수 있습니다.
- 기본 OTA 매니페스트 주소는 `https://github.com/kinorossiuk/dudufix/releases/latest/download/version.json`이며, 리다이렉트 처리와 SHA-256 검증 후 `FileProvider`를 통해 Android 패키지 설치 화면을 엽니다.
- 공식 OTA는 `v<versionName>` 태그를 GitHub에 푸시하면 Actions에서 빌드합니다. `ANDROID_KEYSTORE_BASE64`에 저장한 키로 서명하고 1.0.7부터 사용하는 배포 인증서가 일치할 때 `dudufix-fyt7862s.apk`와 `version.json`을 공개합니다.
- GitHub에서 받은 1.0.6을 설치한 기기에서는 기존 앱을 제거하고 1.0.7을 한 번 설치해야 합니다. 이때 앱 설정이 초기화됩니다. 1.0.7 이후에는 같은 배포 키로 설정을 유지하며 OTA를 이어갑니다.

## 기기 내 음성 제어

- 1.0.4 버전에서는 `설정 → 음성 제어 → 재미나이 호출 대기`를 한 번 켜고 마이크 권한을 허용합니다. `재미나이`를 먼저 부른 다음 안내음이 나면 `볼륨 삼십`, `다음 곡`, `집으로 안내` 등 명령을 한 번 말합니다. 화면이 꺼지면 마이크 대기를 멈추고 화면이 켜지면 재개합니다. 호출 대기는 설정이나 실행 알림에서 끌 수 있습니다.
- 호출 대기를 끈 상태에서는 `마이크 테스트`로 같은 명령을 점검할 수 있습니다. 명령을 말한 뒤 `말하기 완료`를 누릅니다. 완료 신호가 없는 12초 입력은 실행하지 않습니다.
- `음악 재생`은 활성 유튜브 뮤직 세션을 사용하거나 Android 재생 명령으로 앱을 엽니다. 곡 이동·일시정지를 쓰려면 유튜브 뮤직에 재생 세션이 있고 Dudufix에 미디어 알림 접근이 허용돼야 합니다.
- 집 안내는 `집 좌표`에 위도와 경도를 쉼표로 구분해 저장하면 분할 앱의 네이버지도 또는 Google 지도에 좌표를 전달합니다. 집 좌표는 Android 백업에서 제외되는 앱 저장 공간에 보관합니다.
- 음성 인식은 APK에 포함한 [한국어 Zipformer](https://huggingface.co/k2-fsa/sherpa-onnx-zipformer-korean-2024-06-24/tree/4eecf29bd7799383116985ee57ec79239dbab8b4), [sherpa-onnx 2.0.3](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.3), [Silero VAD](https://github.com/snakers4/silero-vad)로 처리합니다.
