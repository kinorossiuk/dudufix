# Dudufix Cockpit

FYT 7862S용 Android 앱입니다. 기본 자유창 PIP는 유튜브 뮤직을 왼쪽에, 네이버지도를 오른쪽에 배치합니다. 주행 HUD에는 시간, 날씨, OBD 수온과 어댑터 입력 전압을 표시합니다. DUDU OS 260210 환경을 대상으로 개발했습니다.

## 다운로드

GitHub Releases에서 최신 공개 버전과 변경사항을 확인할 수 있습니다. [최신 릴리스](https://github.com/kinorossiuk/dudufix/releases/latest) · [일반판 APK](https://github.com/kinorossiuk/dudufix/releases/latest/download/dudufix-fyt7862s.apk) · [PIP 진단판 APK](https://github.com/kinorossiuk/dudufix/releases/latest/download/dudufix-fyt7862s-pip-diagnostics.apk)

저장소의 프리뷰 파일로 주행 화면, 아이콘으로 분류한 설정, OBD 진단을 확인할 수 있습니다. [화면 갤러리](preview/gallery.html) · [주행 미리보기](preview/index.html?view=driving) · [OBD 진단 미리보기](preview/index.html?view=settings&category=obd#obd-diagnostics)

![Dudufix Cockpit의 야간 주행 미리보기. 상단 메뉴 아래에 유튜브 뮤직과 네이버지도가 나란히 배치됩니다.](preview/screenshots/screen-1-driving-night.png)

## 설치 및 초기 설정

1. APK를 내려받아 헤드유닛에 설치합니다. ADB를 쓰는 경우 다운로드한 APK가 있는 폴더에서 `adb install -r dudufix-fyt7862s.apk`를 실행합니다.
2. 앱 목록에서 **Dudufix 설정**을 엽니다. **PIP·실행 → PIP 배치 → HUD 권한 허용**에서 다른 앱 위에 표시를 허용합니다. **앱·권한 → 기기 권한·복구**에서 **Dudufix 듀얼 PIP 분할 실행 서비스**를 켜고 OBD에 필요한 블루투스·위치 권한을 확인합니다.
3. 자유창을 처음 켰거나 재부팅 안내가 나오면 헤드유닛을 완전히 재부팅합니다. 기본 설정에서는 **Dudufix Cockpit** 앱 아이콘으로 듀얼 PIP를 엽니다. 주행 화면에서 **설정**을 열거나 **PIP 재정렬**을 누를 수 있습니다.
4. 절전 후 접근성이 꺼지는 FYT 기기는 PC나 무선 ADB에서 초기 설정 스크립트를 한 번 실행하면 앱이 접근성을 자동 복구할 수 있습니다. 스크립트는 오버레이·자유창 설정도 적용합니다. **앱·권한 → 기기 권한·복구** 및 **로그 바로 전송 (GitHub)** 에서 ADB 설정 명령을 **QR 코드**로 띄워 스마트폰 무선 ADB나 PC로 스캔해 실행할 수도 있습니다. [FYT 초기 설정 스크립트](scripts/grant-fyt-permissions.sh)

이미 PIP가 작동하고 접근성 자동복구 권한만 필요한 경우에는 `adb shell pm grant com.dudufix.cockpit android.permission.WRITE_SECURE_SETTINGS`를 실행합니다. 권한을 부여할 때 열려 있던 화면에는 노란 안내가 남을 수 있습니다. 다른 앱을 열었다가 Dudufix로 돌아와 **앱·권한 → 기기 권한·복구**에서 초록색 등록 표시를 확인하세요.

## 7862S에서 듀얼 PIP 열기

1. 정차한 상태에서 **Dudufix 설정 → PIP·실행**을 엽니다. **DUDU 자유창 PIP**를 선택하고 비율을 **50:50**으로 맞춥니다. 기존 사용자는 업데이트 전 선택한 실행 방식과 비율이 유지됩니다.
2. 다른 앱 위에 표시 권한을 허용하고 **Dudufix 듀얼 PIP 분할 실행 서비스**를 켭니다. 기존 DUDU 접근성 서비스도 그대로 둡니다.
3. **듀얼 PIP 실행**을 누릅니다. 상단에 **설정**과 **PIP 재정렬**이 보이고, 그 아래 왼쪽에 유튜브 뮤직, 오른쪽에 네이버지도가 열리면 정상입니다.

1.1.0부터 Android 10 기반 7862S(`ums512_1h10`)에서는 상단 바가 두 자유창의 제목 표시줄과 최대화·닫기 버튼을 가립니다. 화면 맨 위에 1~2픽셀의 빈틈이 있을 때는 상단 바의 배경을 화면 끝까지 채웁니다. 앱의 검색창과 메뉴는 그 아래에 표시됩니다.

**업데이트 후 제목 표시줄이 남거나 유튜브 뮤직만 전체화면으로 열리는 경우** Android가 기존 창의 위치와 크기를 유지할 수 있습니다. 길안내를 마친 뒤 정차한 상태에서 두 앱의 기존 창을 **닫기(×)** 또는 **뒤로가기**로 닫으세요. 네이버지도에서 종료 안내가 뜨면 뒤로가기를 한 번 더 누릅니다. **Dudufix Cockpit**에서 듀얼 PIP를 다시 시작합니다.

Android 시스템 분할에서도 두 앱을 함께 열 수 있습니다. 이 모드에서는 시계 HUD가 지도 검색창 일부를 가릴 수 있습니다. 두 앱 위에 상단 메뉴를 따로 두려면 자유창 모드를 사용하세요.

## DUDU에서 미등과 네이버지도 테마 연동하기

Android 10 기반 7862S에서 확인한 설정입니다. 정차한 상태에서 적용하세요. DUDU의 전역 테마가 바뀔 때 일부 앱이 다시 열리거나 음악이 잠시 멈출 수 있습니다.

1. **DUDU 설정 → 디스플레이 → 주야간 전환 모드**에서 **라이트 스위치**를 선택하고, 같은 화면의 **고급 설정 → 안드로이드 글로벌 주야간 모드 동기화**를 켭니다.
2. **네이버지도 → MY → 설정 → 화면 테마**를 **시스템 설정**으로 맞춥니다. **시간대에 따라 자동 변경**은 끕니다. 길안내 중 사용하는 **차량 내비게이션 → 야간모드**는 별도 설정입니다.
3. **Dudufix 설정 → 화면·날씨**에서 **미등 연동 자동**을 선택하고 **네이버지도 야간모드 연동**은 끕니다. 시스템 테마 전환은 DUDU에서 담당합니다.
4. 미등을 껐는데도 상단 바만 어둡다면 **미등·야간 테스트**에서 켰을 때와 껐을 때의 밝기를 비교하세요. 두 값이 같으면 **FYT 밝기 감쇠로 미등 감지**를 끕니다. 이제 Android의 주야간 신호로 상단 바가 전환됩니다.

## 주행 기능 및 설정

- **자유창 PIP**가 기본 모드입니다. 앱은 두 창의 배치와 상단 메뉴를 함께 확인하고 정상 배치는 자동으로 유지합니다. 비율과 좌우 위치는 **PIP·실행 → PIP 배치**에서 조정하며, 저장한 비율은 **PIP 재정렬**로 적용합니다.
- **Android 시스템 분할**은 자유창 배치가 안 될 때 **PIP·실행 → PIP 실행 방식**에서 선택합니다. 화면 비율은 Android 분할선을 움직여 조절합니다. 앱을 열 때, 부팅 후, 절전 복귀 후의 자동 실행 여부는 **PIP·실행 → 자동 실행**에서 각각 선택할 수 있습니다.
- **OBD 연결**은 **OBD → OBD 연결 → DUDU OBD 검색**에서 동글을 선택합니다. BLE GATT와 클래식 ELM327(RFCOMM SPP)을 지원합니다. DUDU OS 기본 OBD 설정이 BLE 동글을 사용 중이면 먼저 그 연결을 해제하세요.
- **OBD 수온과 전압**은 각각 냉각수 PID `0105`와 어댑터 입력 전압 `ATRV`를 표시합니다. 차량에서 읽은 수온을 그대로 보여 주며, 수온 응답이 없어도 유효한 전압을 표시합니다. 만료된 값은 각각 `--°C`, `-- V`로 표시합니다.
- **OBD 고장코드 조회·소거**는 차량 OBD에 연결한 후 **OBD → OBD 고장코드 진단**에서 사용합니다. 소거를 확인하면 차량에 요청을 보내고 남은 코드를 재조회합니다.
- **날씨·야간 모드**에서는 GPS 미수신 시 사용할 날씨 기준 도시와 테마를 설정합니다. Android 테마 변경이 허용된 기기는 **네이버지도 야간모드 연동**으로 밝기에 맞춰 시스템 테마를 바꿀 수 있습니다. DUDU에서 이미 전역 동기화를 쓰는 경우 이 스위치를 꺼 두세요. **화면·날씨 → 미등·야간 테스트**에서 감지 상태와 야간 디머를 확인할 수 있습니다.

## 앱 내 OTA 업데이트

1. **Dudufix 설정 → 앱·권한 → 앱 업데이트**에서 **업데이트 확인**을 누릅니다. 기본 주소를 바꿨다면 **OTA 서버 설정 → 기본값 복원**으로 공식 주소를 다시 사용할 수 있습니다. [기본 OTA 매니페스트](https://github.com/kinorossiuk/dudufix/releases/latest/download/version.json)
2. 새 버전이 표시되면 **다운로드 및 설치**를 누르고 Android 설치 화면에서 업데이트를 완료합니다. Android가 설치 권한을 요청하면 Dudufix에 권한을 허용한 뒤 **내려받은 APK 설치하기**를 누릅니다.
3. **공식 GitHub 1.0.7 이후 버전은 기존 설정을 유지한 채 업데이트할 수 있습니다.** 공식 GitHub **1.0.6은 서명이 달라** 기존 앱을 제거한 뒤 최신 APK를 설치해야 합니다. 앱을 제거하면 Dudufix 설정이 초기화됩니다.

공식 PIP 진단판 APK는 처음부터 직접 설치하거나 같은 서명의 기존 Dudufix 위에 덮어 설치할 수 있습니다. 앱 내 기본 OTA는 현재 설치된 판을 업데이트합니다. 두 판을 바꾸려면 **진단판 전환** 또는 **일반판 전환**을 누르세요. 구버전에서 앱 내 설치가 막히면 공식 진단 APK를 직접 설치하세요. [PIP 진단판 APK](https://github.com/kinorossiuk/dudufix/releases/latest/download/dudufix-fyt7862s-pip-diagnostics.apk)

일반판과 PIP 진단판 모두에서 배치 오류가 나거나 **앱·권한 → 로그 바로 전송 (GitHub)** 에서 Fine-Grained PAT를 1회 등록해 두면 **앱에서 바로 전송** 버튼으로 브라우저 로그인 없이 GitHub 이슈를 즉시 생성할 수 있습니다. 전체 기록은 **로그 내보내기**에서 파일 저장·블루투스 공유·브라우저 작성으로 내보낼 수 있습니다.

별도의 OTA 서버를 쓰는 경우 **OTA 서버 주소**에 `version.json` 또는 APK 주소를 입력합니다.

## 기기 내 음성 제어

- **음성 → 음성 제어 → 재미나이 호출 대기**를 켜고 마이크를 허용합니다. **재미나이 → 안내음 → 명령 한 번** 순서로 사용합니다. 예를 들어 `볼륨 삼십`, `다음 곡`, `집으로 안내`를 말할 수 있습니다.
- 화면이 꺼지면 대기를 멈추고 화면이 켜지면 재개합니다. 대기는 설정 또는 알림에서 끌 수 있고, **마이크 테스트**에서는 명령을 말한 뒤 **말하기 완료**를 누릅니다.
- 곡 제목이나 곡 이동·일시정지를 사용하려면 Dudufix의 **미디어 세션 연동**에 알림 접근 권한을 허용하세요. 곡 이동·일시정지에는 유튜브 뮤직 재생 세션이 필요합니다. **집 좌표**에 위도와 경도를 쉼표로 구분해 저장하면 네이버지도 또는 Google 지도에 해당 좌표를 전달합니다.
- 음성 인식은 기기에서 실행합니다. [한국어 Zipformer](https://huggingface.co/k2-fsa/sherpa-onnx-zipformer-korean-2024-06-24/tree/4eecf29bd7799383116985ee57ec79239dbab8b4) · [sherpa-onnx 2.0.3](https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.3) · [Silero VAD](https://github.com/snakers4/silero-vad)

## 빌드 및 검증

```sh
./gradlew testDebugUnitTest lintDebug assembleRelease
```

빌드 결과는 `app/build/outputs/apk/release/app-release.apk`에 생성됩니다. 공식 OTA는 `v<versionName>` 태그가 푸시되면 GitHub Actions가 공유 키로 서명하고, 인증서가 일치하는 경우에만 APK와 `version.json`을 공개합니다. [OTA 워크플로](.github/workflows/release-ota.yml)

`scripts/publish-github-ota.sh`는 게시 전에 APK 내부 버전과 `app/build.gradle.kts` 선언이 일치하는지 확인하고, 업로드가 끝난 뒤에만 릴리스를 공개합니다. 업로드가 중단되면 드래프트가 남아 같은 명령으로 재시도할 수 있습니다.

1.1.0 배포 전 Android 10 기반 7862S 한 대에서 유튜브 뮤직과 네이버지도의 50:50 배치, 제목 표시줄 가림, 화면 위쪽의 밝은 선 제거와 재정렬을 확인했습니다. [실기기 확인 기록](RELEASE_CHECKLIST.md)에서 시험 조건과 남은 항목을 확인할 수 있습니다. 배포할 때는 [릴리스 워크플로](https://github.com/kinorossiuk/dudufix/actions/workflows/release-ota.yml)가 서명 일치와 SHA-256을 확인합니다.
