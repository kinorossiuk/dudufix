# Dudufix Cockpit 코드 리뷰 수정 지시서

기준 커밋: `main` (`ae51aead80`, `1.0.9-fyt7862s`, `versionCode = 11`)

이 문서는 코드 리뷰에서 확인된 9개 항목을 우선순위 및 의존성 순서대로 수정하기 위한 상세 명세입니다. 각 항목의 대상 파일, 라인 번호, 심볼 이름, 원인, 수정 방법, 회귀 테스트 요구사항을 그대로 따르고, 마지막 검증 명령어를 모두 실행해 통과를 확인하세요.

---

## 0. 전역 가드레일 (작업 전 필독)

1. **이모지 절대 금지**: Kotlin, XML, CSS, HTML, JS, JSON, Bash, YAML, Markdown, 주석, UI 문자열, 커밋 메시지 어디에도 이모지를 넣지 마세요 (`check_no_emoji.py` 게이트가 실패합니다).
2. **순수 JVM JUnit4 단위 테스트 제약**:
   - `app/build.gradle.kts`는 Robolectric 없이 `testImplementation("junit:junit:4.13.2")`만 사용하며 `unitTests.isReturnDefaultValues = true`가 설정되어 있지 않습니다.
   - 따라서 단위 테스트가 직접 호출하는 `internal fun` 내부에서는 `android.*` (`Uri`, `Log`, `SystemClock`, `PackageManager`, `Rect` 등) 또는 `org.json.*` (`JSONObject`)를 호출하면 `RuntimeException: Method ... not mocked`로 테스트가 실패합니다.
   - 단위 테스트 대상 로직은 반드시 순수 Kotlin 타입(`String`, `Long`, `Int`, `Boolean`, `File`, `data class` 등)만 받는 `internal fun`으로 분리하고, Android 프레임워크 호출은 얇은 래퍼 호출부에 두세요.
3. **기존 회귀 테스트 계약 유지**:
   - 기존 82개 단위 테스트를 모두 유지하고 통과시켜야 합니다.
   - 예외적으로 `Task 3`에서 매니페스트 `sha256` 64자리 검증을 강화할 때만 `OtaUpdaterTest.parsesManifestWithRelativeApkFileAndEscapedNotes`의 기존 16자리 더미 해시(`"ABCDEF0123456789"`)를 64자리 유효 16진수 문자열로 갱신하세요.
   - `ReviewRegressionTest.coolantShowsMeasuredTemperatureAndMissingVoltageClearsThePreviousValue`가 검증하는 `withLiveReadings(..., voltage = null, voltageQueried = true)`의 동작은 변경하지 마세요.
4. **작업 순서**: `Task 1`부터 `Task 9`까지 순서대로 반영한 뒤, 섹션 10의 최종 검증 명령어를 모두 실행해 종료 코드 `0`을 확인하세요.

---

## Task 1 [High] — Freeform PIP 실행 시 `cockpitVisible` 미해제로 인한 상단 메뉴 타임아웃 수정

### 대상 파일 및 심볼
- `app/src/main/java/com/dudufix/cockpit/MainActivity.kt` (`launchPip`, 125~128행)
- `app/src/main/java/com/dudufix/cockpit/service/SplitScreenOrchestrator.kt` (`launchFreeformDualPip`, 459~473행)

### 원인
- `launchFreeformDualPip`은 두 자유창 배치 후 `DudufixHudOverlayService.isFreeformTopBarVisible()`이 `true`가 될 때까지 최대 5초(`FREEFORM_TOP_BAR_TIMEOUT_MILLIS`)를 대기합니다.
- 그러나 `MainActivity.launchPip()`는 `finish()`나 `DudufixHudOverlayService.setCockpitVisible(false)`를 호출하지 않으며, `MainActivity`는 `onStop()`에서만 `setCockpitVisible(false)`를 호출합니다.
- Android 10에서 상단 46dp 영역을 비워 두고 뜨는 `WINDOWING_MODE_FREEFORM` 창 두 개는 하단 전체화면 `MainActivity`를 완전히 가리지 않아 `MainActivity`가 `onStop()` 대신 `onPause()`에 머물 수 있습니다.
- 특히 이미 두 자유창이 기대 좌표에 있어 `ensureFreeformPane`이 조기 반환하거나 전환 직후 `window.root`가 일시적으로 `null`이면 접근성 서비스도 `setCockpitVisible(false)`를 호출하지 못해 `cockpitVisible == true`가 유지되고, 상단 바가 `View.GONE` 상태로 남아 5초 후 실패 화면(`showLaunchFailure`)으로 떨어집니다.

### 수정 방법
1. `MainActivity.kt`의 `launchPip()`에서 `showSettings = false` 직후 `DudufixHudOverlayService.setCockpitVisible(false)`를 호출합니다.
   ```kotlin
   private fun launchPip() {
       showSettings = false
       DudufixHudOverlayService.setCockpitVisible(false)
       SplitScreenOrchestrator.launchDualSplit(this, forceResize = true)
   }
   ```
2. `SplitScreenOrchestrator.kt`의 `launchFreeformDualPip()` 464행(`DudufixHudOverlayService.setTopBarTemporarilyHidden(false)`) 직전에도 두 자유창 배치가 이미 검증된 시점이므로 `DudufixHudOverlayService.setCockpitVisible(false)`를 호출합니다.
   - 만약 이후 검증이 실패하더라도 `showLaunchFailure`가 `MainActivity`를 다시 열면 `MainActivity.onResume()`에서 `setCockpitVisible(true)`가 다시 설정됩니다.

### 검증 포인트
- Freeform PIP 실행 시 두 앱 배치가 완료되면 `cockpitVisible`이 즉시 `false`가 되어 `DudufixHudOverlayService`의 `combine(cockpitVisible, temporarilyHidden)` 수집기가 상단 바를 `View.VISIBLE`로 전환해야 합니다.

---

## Task 2 [High] — OTA 캐시 APK의 버전·릴리스 일치 검증 및 구버전 캐시 정리

### 대상 파일 및 심볼
- `app/src/main/java/com/dudufix/cockpit/domain/ota/OtaUpdater.kt` (`CachedOtaApk`, `cachedApk`, `downloadApk`, 180~297행)
- `app/src/main/java/com/dudufix/cockpit/ui/OtaSettingsPanel.kt` (`installableCachedOtaApk`, `OtaControls`, 79~85행, 125~141행, 265~275행, 403~420행)
- `app/src/test/java/com/dudufix/cockpit/ReviewRegressionTest.kt` (`cachedOtaApkOnlyInstallsForTheSameServer`, 176~184행)

### 원인
- `dudufix-update-<sha256(serverUrl).take(16)>.apk` 파일명에 서버 URL만 인코딩되어 있어, 앱 인플레이스 업데이트 완료 후에도 `cacheDir/ota/`에 남아 있는 구버전 APK가 설정 재진입 시 `내려받은 APK 설치하기` 버튼으로 계속 표시됩니다.
- 또한 차기 신규 버전(`availableRelease`)을 조회한 직후에도 디스크에 남아 있던 이전 버전 APK에 대한 설치 버튼이 함께 노출되어 사용자가 구버전 설치기를 열게 됩니다.
- `downloadApk`가 `.apk.part`만 정리하고 다른 서버 해시의 오래된 `.apk`(음성 모델 포함 약 107MB)는 삭제하지 않아 저장공간이 누적 점유됩니다.

### 수정 방법
1. `OtaUpdater.kt`:
   - `CachedOtaApk` 데이터 클래스에 `versionCode: Long`을 추가합니다.
     ```kotlin
     internal data class CachedOtaApk(
         val file: File,
         val serverUrl: String?,
         val versionCode: Long
     )
     ```
   - `cachedApk(context: Context, serverUrl: String, currentVersionCode: Long): CachedOtaApk?` 시그니처로 확장합니다.
   - `apk.isFile`인 경우 `context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)`으로 아카이브 정보를 읽어:
     - `archiveInfo == null`이거나 `archiveInfo.packageName != context.packageName`이거나 `PackageInfoCompat.getLongVersionCode(archiveInfo) <= currentVersionCode`이면 해당 노후/무효 `apk.delete()`를 수행하고 `null`을 반환합니다.
     - 조건을 만족할 때만 `CachedOtaApk(apk, serverUrl, archiveVersionCode)`를 반환합니다.
   - `downloadApk` 진입 시 기존 `.apk.part` 정리와 함께, `otaDir`에서 `file.name.startsWith("$OTA_APK_PREFIX-") && file.name.endsWith(".apk") && file.name != targetFile.name`인 이전 서버 해시 `.apk` 파일도 함께 삭제합니다.
2. `OtaSettingsPanel.kt`:
   - 순수 함수 `installableCachedOtaApk`를 다음과 같이 확장합니다(기존 호출부 호환이 필요하면 기본 인자 제공 가능):
     ```kotlin
     internal fun installableCachedOtaApk(
         cachedApk: File?,
         cachedUrl: String?,
         currentUrl: String?,
         cachedVersionCode: Long = Long.MAX_VALUE,
         currentVersionCode: Long = 0L,
         checkedRelease: OtaReleaseInfo? = null
     ): File? = cachedApk?.takeIf {
         cachedUrl != null &&
             cachedUrl == currentUrl &&
             cachedVersionCode > currentVersionCode &&
             (checkedRelease == null || cachedVersionCode == checkedRelease.versionCode)
     }
     ```
   - `OtaControls`에서 `cachedApkVersionCode` 상태를 함께 기억하고, `OtaUpdater.cachedApk(context, ..., currentCode)` 호출 결과의 `versionCode`로 갱신합니다. 다운로드 성공 직후(`downloadApk` 반환 시)에도 `cachedApkVersionCode = release.versionCode`를 설정하되 `finally`에서 `OtaUpdater.cachedApk(context, url, currentCode)`를 다시 읽어 디스크 상태와 동기화합니다.
   - 403행 `installableCachedOtaApk(...)` 호출 시 `cachedVersionCode = cachedApkVersionCode`, `currentVersionCode = currentCode`, `checkedRelease = release`를 전달합니다.

### 추가해야 할 단위 테스트
- `ReviewRegressionTest.kt`:
  - `cachedVersionCode <= currentVersionCode`이면 `installableCachedOtaApk`가 `null`을 반환함을 검증.
  - `checkedRelease`가 `versionCode = 12`인데 캐시된 APK가 `versionCode = 11`이면 `null`을 반환하고, `versionCode = 12`일 때만 해당 `File`을 반환함을 검증.

---

## Task 3 [High] — OTA 리다이렉트 다운그레이드 차단, 다운로드 바이트 길이 검증, 매니페스트 파서 보강

### 대상 파일 및 심볼
- `app/src/main/java/com/dudufix/cockpit/domain/ota/OtaUpdater.kt` (`parseManifestJson`, `downloadApk`, `openHttpGet`, `findJsonKeyValueStart`, 95~124행, 235~290행, 322~426행)
- `app/src/test/java/com/dudufix/cockpit/OtaUpdaterTest.kt`

### 원인
- `openHttpGet`이 리다이렉트를 수동 추적하면서 `validateOtaUrl`만 검사하므로 `https://` 요청이 평문 `http://`로 다운그레이드 리다이렉트되어도 차단하지 않습니다.
- `parseManifestJson`에서 `sha256`이 빈 문자열이어도 허용되므로, 매니페스트 기반 OTA에서 해시 검증이 생략될 수 있습니다.
- `downloadApk`가 `headerLength` / `release.apkSizeBytes`로 진행률은 계산하지만 완료 후 `downloaded` 바이트 수 일치 여부를 검증하지 않아, 조기 EOF로 잘린 파일도 앞 4바이트(`PK\x03\x04`)만 맞으면 정상 캐시로 커밋됩니다.
- `findJsonKeyValueStart`가 중첩 `{}`/`[]` 깊이를 추적하지 않아 하위 객체의 동명 키가 최상위 매니페스트 필드를 가릴 수 있습니다.

### 수정 방법
1. **리다이렉트 다운그레이드 차단 (`OtaUpdater.kt`)**:
   - 순수 함수 `internal fun resolveSafeRedirectUrl(currentUrl: String, location: String): String?`를 추가합니다.
   - `URI(currentUrl).resolve(location.trim()).toString()`을 `validateOtaUrl`로 검증하고, `URI(currentUrl).scheme.equals("https", ignoreCase = true)`인데 대상 URL의 스킴이 `"http"`이면 `null`을 반환합니다.
   - `openHttpGet` 343~346행에서 이 함수를 사용하고 `null`이면 `IllegalStateException("유효하지 않거나 보안이 약화된 리다이렉트 주소입니다.")`를 던집니다.
2. **매니페스트 SHA-256 필수화 (`OtaUpdater.kt`, `OtaUpdaterTest.kt`)**:
   - `parseManifestJson`에서 `private val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")`로 검증해 일치하지 않으면 `IllegalArgumentException("유효한 OTA SHA-256 해시가 필요합니다.")`를 던집니다.
   - 직접 APK URL(`isDirectApkUrl(validUrl)`)은 `parseManifestJson`을 거치지 않으므로 기존처럼 동작합니다.
   - `OtaUpdaterTest.parsesManifestWithRelativeApkFileAndEscapedNotes`의 `"sha256"` 픽스처를 64자리 유효 16진수 문자열(예: `"abcdef0123456789".repeat(4)` 대문자 입력 -> 소문자 검증)로 갱신합니다.
3. **다운로드 바이트 길이 검증 (`OtaUpdater.kt`)**:
   - `downloadApk`에서 스트림 복사 종료 직후, ZIP 매직 검사 전에 다음을 검증합니다:
     - `headerLength > 0L && downloaded != headerLength`이면 `partFile.delete()` 후 `IllegalStateException("APK 다운로드 크기가 일치하지 않습니다 ($downloaded / $headerLength bytes).")` 발생.
     - `release.apkSizeBytes > 0L && downloaded != release.apkSizeBytes`이면 `partFile.delete()` 후 `IllegalStateException("APK 파일 크기가 매니페스트와 일치하지 않습니다 ($downloaded / ${release.apkSizeBytes} bytes).")` 발생.
4. **JSON 파서 최상위 키 매칭 보강 (`OtaUpdater.kt`)**:
   - `findJsonKeyValueStart`에서 문자열 밖의 `{`/`}`(`braceDepth`)와 `[`/`]`(`bracketDepth`) 및 키 위치 여부(`expectingKey`)를 추적해 `braceDepth == 1 && bracketDepth == 0 && expectingKey`일 때만 `token == key`와 뒤따르는 `:`를 매칭합니다.
   - 값 위치의 문자열(예: `"notes": "..."`)이나 중첩 객체(`"previous": { "versionCode": 99 }`) 내부의 키는 무시되도록 구현합니다.

### 추가해야 할 단위 테스트
- `OtaUpdaterTest.kt`:
  - `resolveSafeRedirectUrl`: `https -> https` 허용, `http -> https` 허용, 상대 경로 해석 허용, `https -> http` 거부(`null`), `ftp://` 거부(`null`).
  - `parseManifestJson`: `sha256` 누락 또는 64자리 미만/비-16진수 입력 시 `IllegalArgumentException` 발생.
  - `parseManifestJson`: 중첩 객체 `{ "previous": { "versionCode": 99, "versionName": "old" }, "versionCode": 11, ... }`에서 최상위 `versionCode = 11`과 `versionName`을 정확히 읽음.

---

## Task 4 [High] — 부팅/절전 분할 실행 큐 병합(`waitForBootBinding` 보존) 및 세로 모드 시스템 분할 판정 수정

### 대상 파일 및 심볼
- `app/src/main/java/com/dudufix/cockpit/service/SplitScreenOrchestrator.kt` (`launchDualSplit`, `areTwoSystemSplitPanes`, `isAlreadySystemSplitLayout`, 120~122행, 284~345행, 823~875행)
- `app/src/test/java/com/dudufix/cockpit/ReviewRegressionTest.kt`

### 원인
- `AndroidManifest.xml`에 `MainActivity`가 `HOME` 카테고리를 선언하고 있어 콜드 부팅 시 `BOOT_COMPLETED`보다 먼저 실행될 수 있습니다. 이 초기 실행(`currentLaunchWakeLike = false`) 중에 `BOOT_COMPLETED`(`waitForBootBinding = true`, `queueIfBusy = true`)가 `pendingLaunch`에 등록된 직후 `ACTION_SCREEN_ON`/`ACTION_USER_PRESENT`(`waitForBootBinding = false`, `queueIfBusy = true`)가 도착하면 `pendingLaunch`가 덮어씌워져 `waitForBootBinding = true`가 유실됩니다.
- `areTwoSystemSplitPanes` 830~831행이 세로 모드(`isLandscape == false`)에서도 `.top`이 아닌 `first.left <= second.left`로 정렬하여, `first`가 하단 창이고 `second`가 상단 창이면 항상 `false`를 반환합니다.
- `isAlreadySystemSplitLayout` 872행이 세로 모드에서도 두 창 모두 `top < freeformTopThreshold`일 것을 요구해, 하단 창이 화면 중간에서 시작하는 세로 상하 분할을 항상 `false`로 판정하고 기존 분할을 토글 해제합니다.

### 수정 방법
1. **대기열 병합 모델 도입 (`SplitScreenOrchestrator.kt`)**:
   - 순수 데이터 클래스 및 병합 함수를 추가합니다:
     ```kotlin
     internal data class PendingWakeLaunch(
         val waitForBootBinding: Boolean,
         val automatic: Boolean,
         val forceResize: Boolean,
         val cancellableRecovery: Boolean
     )

     internal fun mergePendingWakeLaunch(
         existing: PendingWakeLaunch?,
         incoming: PendingWakeLaunch
     ): PendingWakeLaunch = if (existing == null) {
         incoming
     } else {
         PendingWakeLaunch(
             waitForBootBinding = existing.waitForBootBinding || incoming.waitForBootBinding,
             automatic = existing.automatic && incoming.automatic,
             forceResize = existing.forceResize || incoming.forceResize,
             cancellableRecovery = existing.cancellableRecovery && incoming.cancellableRecovery
         )
     }
     ```
   - `SplitScreenOrchestrator`의 `pendingLaunch: (() -> Unit)?` 대신 `private var pendingWakeLaunch: PendingWakeLaunch? = null`과 `private var pendingWakeContext: Context? = null`을 보관합니다.
   - `shouldQueueWakeLaunch(queueIfBusy, currentLaunchWakeLike)`가 `true`일 때 `pendingWakeLaunch = mergePendingWakeLaunch(pendingWakeLaunch, PendingWakeLaunch(...))` 및 `pendingWakeContext = appContext`를 저장합니다.
   - `finally` 블록에서 `queued = pendingWakeLaunch`, `queuedCtx = pendingWakeContext`를 꺼내고 둘 다 `null`로 초기화한 뒤, `queued != null && queuedCtx != null`이면 `launchGate.abort()` 후 `launchDualSplit(...)`을 재호출합니다.
2. **세로 모드 분할 판정 수정 (`SplitScreenOrchestrator.kt`)**:
   - `areTwoSystemSplitPanes`:
     ```kotlin
     internal fun areTwoSystemSplitPanes(
         first: FreeformWindowRect?,
         second: FreeformWindowRect?,
         isLandscape: Boolean,
         splitExtent: Int
     ): Boolean {
         if (first == null || second == null) return false
         val firstLeads = if (isLandscape) first.left <= second.left else first.top <= second.top
         val primary = if (firstLeads) first else second
         val secondary = if (firstLeads) second else first
         return areSystemSplitPanes(primary, secondary, isLandscape, splitExtent)
     }
     ```
   - `isAlreadySystemSplitLayout` 869~872행:
     ```kotlin
     val aboveFreeformTop = if (isLandscape) {
         left.top < freeformTopThreshold && right.top < freeformTopThreshold
     } else {
         minOf(left.top, right.top) < freeformTopThreshold
     }
     if (!aboveFreeformTop) return false
     ```

### 추가해야 할 단위 테스트
- `ReviewRegressionTest.kt`:
  - `mergePendingWakeLaunch`: `waitForBootBinding = true`인 부팅 요청 뒤에 `waitForBootBinding = false`인 절전 복귀 요청이 병합되어도 `waitForBootBinding == true`가 유지됨을 검증.
  - `areTwoSystemSplitPanes` 및 `isAlreadySystemSplitLayout`: 세로 화면(`isLandscape = false`, `splitExtent = 1280`, 상단 `[0, 24, 720, 636]`, 하단 `[0, 644, 720, 1280]`)에서 정순·역순 모두 `true`를 반환하고, 상단 창이 자유창 탑라인(`top = 70`) 아래에 있으면 `false`를 반환함을 검증.

---

## Task 5 [Medium] — OBD BLE GATT 쓰기 동기화, 프롬프트 시퀀스 카운터, 수온 미지원 탐색 완화, 버퍼 상한

### 대상 파일 및 심볼
- `app/src/main/java/com/dudufix/cockpit/domain/obd/ObdCoolantManager.kt` (266~276행, 701~778행, 809~992행, 1023~1115행)

### 원인
- `sendBleCommand`가 `lastBlePromptMillis > beforePrompt`(밀리초 단위)로 프롬프트 수신을 감지하므로 동일 밀리초 내에 응답이 도착하면 2.2초 타임아웃까지 대기합니다.
- `WRITE_TYPE_DEFAULT`를 사용하면서 `BluetoothGattCallback.onCharacteristicWrite`를 대기하지 않아 `0105\r` 직후 지연 없이 호출되는 `ATRV\r`의 `writeCharacteristic`이 Android `BluetoothGatt` busy 상태로 `false`를 반환할 수 있고, 이때 `publishCoolant(..., voltage = null, voltageQueried = true)`가 직전 전압을 `-- V`로 즉시 지웁니다.
- 차량이 `0105`를 지원하지 않고 `ATRV`만 응답하는 경우, `consecutiveMisses == 2`에서 설정된 `needsProtocolSearch = true`가 이후 영구히 해제되지 않아 매 주기 5.5~6초씩 지연됩니다.
- `publishVoltage`가 `reconnectAttempt`를 리셋하지 않으며, `bleResponseBuffer`와 `sendSpp`의 `buf`에 크기 상한이 없습니다.

### 수정 방법
1. **프롬프트 시퀀스 카운터**:
   - `lastBlePromptMillis` 대신 `private val blePromptSeq = AtomicLong(0)`을 도입하고 `appendBleChunk`에서 `text.contains(">")`일 때 `blePromptSeq.incrementAndGet()`을 호출합니다.
   - `sendBleCommand`에서는 `beforeSeq = blePromptSeq.get()`을 기록하고 루프에서 `blePromptSeq.get() != beforeSeq`로 프롬프트 도착을 판정합니다.
2. **GATT 쓰기 완료 동기화**:
   - `private val bleWriteSeq = AtomicLong(0)`을 두고 `BluetoothGattCallback`에 `onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int)`를 오버라이드해 `if (connectionId.get() == id) bleWriteSeq.incrementAndGet()`을 호출합니다.
   - `sendBleCommand`에서 `writeType == BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT`인 경우, `writeCharacteristic` 호출 전 `beforeWriteSeq = bleWriteSeq.get()`을 기록하고, 프롬프트(`>`)를 받았더라도 아직 `bleWriteSeq.get() == beforeWriteSeq`이면 최대 `BLE_WRITE_SETTLE_TIMEOUT_MILLIS = 300L`까지 `delay(20L)`로 쓰기 콜백 완료를 대기한 뒤 반환합니다.
3. **수온 미지원 차량 탐색 완화 및 백오프 리셋**:
   - `startBlePollingLoop`과 `connectClassicSpp` 모두에서 `consecutiveMisses == 2` 재초기화 이후 다음 주기(`consecutiveMisses >= 3`)에서도 `tempC == null`이면 `needsProtocolSearch = false`로 전환합니다.
   - `publishVoltage`에서도 유효한 전압이 수신되면 `reconnectAttempt = 0`과 `nextReconnectAtMillis = 0L`을 리셋합니다.
4. **스트림 응답 버퍼 상한 및 탐색 최적화**:
   - `private const val MAX_RESPONSE_CHARS = 16 * 1024`를 추가합니다.
   - `appendBleChunk`에서 `bleResponseBuffer.length < MAX_RESPONSE_CHARS`일 때만 남은 용량만큼 append합니다.
   - `sendSpp`에서 `var sawSearching = false` 플래그를 두고, `buf.length < MAX_RESPONSE_CHARS`일 때만 append하며, `ch == '\r' || ch == '\n' || ch == '.' || buf.length % 16 == 0` 등 제한적 시점에만 `!sawSearching` 조건으로 `buf.contains("SEARCHING", ignoreCase = true)`를 갱신해 `O(N^2)` 스캔을 방지합니다.

### 주의사항
- `withLiveReadings`의 시그니처와 동작은 변경하지 마세요(`ReviewRegressionTest` 기존 테스트 유지).

---

## Task 6 [Medium] — 시스템 바 인셋 계산 개선 (`navigation_bar_height` 무조건 차감 방지)

### 대상 파일 및 심볼
- `app/src/main/java/com/dudufix/cockpit/service/FreeformPipBounds.kt` (`computeActiveFreeformPipLayout`, `measureFreeformScreenSize`, `readSystemBarDimensionPx`, 35~62행, 212~234행)

### 원인
- `readSystemBarDimensionPx(context, "navigation_bar_height")`는 하단 내비게이션 바가 없는 차량용 헤드유닛에서도 프레임워크 기본 리소스 값(48dp)을 반환합니다. 하단 바가 없는 기기에서는 하단 48dp가 비고, 실제 작업 영역과 다를 경우 OS가 자유창을 클램핑하면서 `FREEFORM_LAYOUT_TOLERANCE_PX = 8` 판정이 실패할 수 있습니다.

### 수정 방법
- 순수 함수 `computeFreeformPipBounds(...)`의 시그니처와 계산식은 그대로 유지합니다(기존 단위 테스트 보존).
- `FreeformPipBounds.kt`에 실제 시스템 바 높이를 계산하는 헬퍼 `private fun measureSystemBarHeightsPx(context: Context, realScreenHeightPx: Int): Pair<Int, Int>`를 추가합니다:
  - API 30(`Build.VERSION_CODES.R`) 이상: `wm.currentWindowMetrics.windowInsets`에서 `WindowInsets.Type.statusBars()`의 `top`과 `WindowInsets.Type.navigationBars()`의 `bottom`을 사용합니다(0이면 `status_bar_height` 리소스 폴백 여부를 신중히 검토하되, `getInsetsIgnoringVisibility`를 사용해 숨김 상태에서도 일관된 값을 얻음).
  - API 29(Android 10, 주 타겟):
    - `statusBarH = readSystemBarDimensionPx(context, "status_bar_height")`
    - `val appDm = DisplayMetrics(); wm.defaultDisplay?.getMetrics(appDm)`으로 앱 사용 가능 높이 `appDm.heightPixels`를 얻은 뒤, `appDm.heightPixels in 1..realScreenHeightPx`이면 `navBarH = (realScreenHeightPx - appDm.heightPixels).coerceAtLeast(0)`으로 실제 하단 시스템 바 차이를 계산합니다. (단, Android 10에서 `getMetrics`는 상태바 높이를 포함하고 하단 내비게이션 바만 제외하므로 `realScreenHeightPx - appDm.heightPixels`가 하단 내비게이션 바 높이입니다. 만약 `appDm.heightPixels <= 0`이면 `hasHardwareNavBar` 여부인 `config_showNavigationBar` 불리언 리소스가 `true`일 때만 `navigation_bar_height`를 읽고 아니면 `0`을 반환합니다.)
- `computeActiveFreeformPipLayout`에서 위 헬퍼로 `(statusBarH, navBarH)`를 얻어 `computeFreeformPipBounds`에 전달합니다.

---

## Task 7 [Medium] — 동적 브로드캐스트 리시버 권한 일관화 및 패시브 OBD 브로드캐스트 충돌 방지

### 대상 파일 및 심볼
- `app/src/main/java/com/dudufix/cockpit/service/ReceiverCompat.kt` (`safeRegisterReceiver`)
- `app/src/main/java/com/dudufix/cockpit/service/DudufixSplitAccessibilityService.kt` (`registerWakeReceivers`, 125~138행)
- `app/src/main/java/com/dudufix/cockpit/domain/obd/ObdCoolantManager.kt` (`passiveReceiver`, 344~365행)
- `app/src/test/java/com/dudufix/cockpit/ReviewRegressionTest.kt`

### 원인
- `AndroidManifest.xml`의 정적 `FytStaticWakeReceiver`는 `android:permission="android.permission.DEVICE_POWER"`로 보호되어 있으나, `DudufixSplitAccessibilityService`의 동적 `fytWakeReceiver`는 송신자 권한 없이 `exported = true`로 등록되어 서드파티 앱이 `com.syu.ms.action.WAKEUP`을 보내 창 강제 재배치를 유발할 수 있습니다.
- Android 10~12에서 `ACTION_PASSIVE_OBD_COOLANT` 동적 리시버가 외부에 열려 있으며, 실제 블루투스 OBD 연결 중 패시브 브로드캐스트가 수신되면 `deviceAddress`가 `"INTENT"`로 덮어써져 1초 워치독이 정상 블루투스 세션을 끊고 재연결합니다.

### 수정 방법
1. `ReceiverCompat.kt`:
   ```kotlin
   @SuppressLint("UnspecifiedRegisterReceiverFlag")
   internal fun Context.safeRegisterReceiver(
       receiver: BroadcastReceiver,
       filter: IntentFilter,
       exported: Boolean = false,
       broadcastPermission: String? = null
   ) {
       if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
           val flag = if (exported) Context.RECEIVER_EXPORTED else Context.RECEIVER_NOT_EXPORTED
           try {
               registerReceiver(receiver, filter, broadcastPermission, null, flag)
               return
           } catch (_: Throwable) {
               // Fall through on OEM ROMs with broken API 33+ hooks
           }
       }
       runCatching {
           if (broadcastPermission != null) {
               registerReceiver(receiver, filter, broadcastPermission, null)
           } else {
               registerReceiver(receiver, filter)
           }
       }
   }
   ```
2. `DudufixSplitAccessibilityService.kt` 136행:
   ```kotlin
   safeRegisterReceiver(
       fytWakeReceiver,
       fytFilter,
       exported = true,
       broadcastPermission = "android.permission.DEVICE_POWER"
   )
   ```
3. `ObdCoolantManager.kt`:
   - 순수 헬퍼를 추가합니다:
     ```kotlin
     internal fun shouldAcceptPassiveObdBroadcast(
         hasActiveHardwareTransport: Boolean,
         pollLoopActive: Boolean,
         currentStatus: ObdConnectionStatus,
         configuredAddress: String,
         configuredMode: ObdConnectionMode
     ): Boolean {
         if (hasActiveHardwareTransport || pollLoopActive) return false
         val hardwareConfigured = configuredAddress.isNotBlank() && configuredMode != ObdConnectionMode.SIMULATION
         if (hardwareConfigured && currentStatus == ObdConnectionStatus.CONNECTING) return false
         return true
     }
     ```
   - `passiveReceiver.onReceive`에서 위 헬퍼가 `false`이면 즉시 `return`하여 활성 블루투스 OBD 세션을 보호합니다.

### 추가해야 할 단위 테스트
- `ReviewRegressionTest.kt`: `shouldAcceptPassiveObdBroadcast`가 활성 트랜스포트/폴링 루프/연결 시도 중에는 `false`, 미연결·미설정 상태에서는 `true`를 반환함을 검증.

---

## Task 8 [Medium] — CI 릴리스 워크플로 fail-closed 처리 및 `scripts/publish-github-ota.sh` 안전성 강화

### 대상 파일
- `.github/workflows/release-ota.yml` (87~189행)
- `scripts/publish-github-ota.sh` (48~110행)

### 원인
- `.github/workflows/release-ota.yml` 171행에서 현재 `latest` 릴리스의 `version.json` 다운로드가 실패하면 오류를 무시하고 `LATEST_FLAG="--latest"`를 유지하므로(fail-open), 일시적 네트워크 오류 시 구버전이 `latest`로 승격될 수 있습니다.
- `scripts/publish-github-ota.sh`는 `GITHUB_TOKEN` 미설정 시 서명 검증을 건너뛰어 디버그 키 APK를 수동 업로드용으로 안내하며, 업로드 시에도 기존 공개 릴리스의 에셋을 덮어쓰기 보호 없이 먼저 삭제합니다. 또한 62~75행의 비인용 `<<PY` 블록에 `${NOTES}`를 직접 치환해 따옴표/특수문자 포함 시 Python 문법 오류나 코드 실행 위험이 있습니다.

### 수정 방법
1. `.github/workflows/release-ota.yml`:
   - `Prepare dist artifacts and version manifest` 단계(102~120행): `VERSION_CODE`, `VERSION_NAME`, `TAG_NAME`, `APK_SIZE`, `APK_SHA256`를 환경변수로 전달하고 인용된 `python3 - <<'PY'`에서 `os.environ[...]`으로 읽어 `dist/version.json`을 작성합니다.
   - `Publish GitHub Release assets` 단계(166~179행): `CURRENT_LATEST_TAG`가 비어 있지 않고 `"$TAG"`와 다를 때 `gh release download "$CURRENT_LATEST_TAG" --pattern version.json --dir "$LATEST_DIR"`이 실패하거나 `CURRENT_LATEST_CODE`가 양의 정수가 아니면 `echo "::error::Failed to read versionCode from current latest release $CURRENT_LATEST_TAG."` 출력 후 `exit 1`로 실패(fail-closed) 처리합니다.
2. `scripts/publish-github-ota.sh`:
   - `DUDUFIX_OTA_KEYSTORE` 또는 `GITHUB_TOKEN`이 설정된 경우 항상 `bash scripts/verify-ota-signer.sh "$RELEASE_APK"`를 실행합니다. 둘 다 비어 있으면 `"Warning: Built without DUDUFIX_OTA_KEYSTORE (debug-signed). Do NOT upload this APK to official GitHub OTA."` 경고를 출력합니다.
   - 62~75행 `dist/version.json` 생성을 환경변수 전달 + 인용된 `python3 - <<'PY'`로 변경하고 `"apkUrl": f"https://github.com/{os.environ['REPO']}/releases/download/{os.environ['TAG']}/dudufix-fyt7862s.apk"`를 포함합니다.
   - `GITHUB_TOKEN` 업로드 블록(78~103행): 기존 동일 태그 릴리스가 이미 존재하고 `draft == False`이면 기존 에셋 `version.json`의 `sha256`과 `APK_SHA256`을 비교해 다를 경우 에러 메시지를 출력하고 `exit 1`로 중단하여 공개 릴리스 덮어쓰기를 차단합니다.

---

## Task 9 [Low] — UI 접근성 시맨틱·파괴적 액션 토큰 일관화, `preview/theme.css` 하드코딩 제거, 시계 시간대, 미사용 코드 및 `README.md` 정리

### 대상 파일
- `app/src/main/java/com/dudufix/cockpit/ui/CockpitScreen.kt`
- `app/src/main/java/com/dudufix/cockpit/ui/ObdDiagnosticsPanel.kt`
- `app/src/main/java/com/dudufix/cockpit/service/DudufixHudOverlayService.kt`
- `app/src/main/java/com/dudufix/cockpit/service/MediaSessionNotificationService.kt`
- `app/src/main/java/com/dudufix/cockpit/ui/icons/CockpitVectors.kt`
- `preview/theme.css`
- `README.md`

### 수정 방법
1. **`CockpitScreen.kt`**:
   - 6개의 `Switch` 행(`앱을 열 때`, `기기 부팅 후`, `절전 복귀 후`, `네이버지도 야간모드 연동`, `FYT 밝기 감쇠로 미등 감지`, `24시간 시계`)을 `Modifier.heightIn(min = tokens.controlMd).toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)`가 적용된 공통 컴포저블(예: `LabeledSwitchRow`)로 묶고 내부 `Switch`는 `onCheckedChange = null`로 설정합니다 (`androidx.compose.foundation.selection.toggleable` 임포트).
   - 선택형 `OutlinedButton` 그룹(`WeatherCodeMapper.KOREAN_CITIES`, `ThemeMode.entries`, `PipLaunchMode.entries`, `ObdConnectionMode.entries`, `illBrightnessThreshold`, `nightDimmerPercent`)의 `Modifier`에 `.semantics { this.selected = selected }`를 추가합니다.
   - `setSplitRatio`(446행), `swapPackages`(547행), `updatePackages`(867행) 저장 후 `if (overlayGranted) DudufixHudOverlayService.startOrUpdate(context)`를 호출해 홈으로 바로 빠져나가도 오버레이 서비스의 `cachedConfig`/`resolvedLeftPkg`/`resolvedRightPkg`가 즉시 갱신되도록 합니다.
   - 120~129행 시계 루프도 `SimpleDateFormat` 대신 `java.time.ZonedDateTime.now()` + `java.time.format.DateTimeFormatter.ofPattern(timePattern, Locale.KOREA)`로 교체합니다.
2. **`ObdDiagnosticsPanel.kt`**:
   - 81~88행 `고장코드 소거` 트리거를 `OutlinedButton` 대신 파괴적 액션 토큰을 사용하는 `Button`으로 통일합니다:
     ```kotlin
     Button(
         onClick = { confirmClear = true },
         enabled = canDiagnose && !result?.codes.isNullOrEmpty(),
         modifier = Modifier.heightIn(min = tokens.controlMd),
         colors = ButtonDefaults.buttonColors(
             containerColor = tokens.actionDestructive,
             contentColor = tokens.textOnAction,
             disabledContainerColor = tokens.surfaceDisabled,
             disabledContentColor = tokens.textDisabled
         )
     ) {
         Text("고장코드 소거")
     }
     ```
   - 100~102행 확인 `AlertDialog`의 `dismissButton`을 파란색 기본 `TextButton` 대신 `CockpitScreen.kt`와 동일한 중립 `OutlinedButton(onClick = { confirmClear = false }, border = BorderStroke(tokens.borderThin, tokens.borderStrong)) { Text("취소", color = tokens.textPrimary) }`로 통일합니다 (`BorderStroke`, `OutlinedButton` 확인).
3. **`preview/theme.css`**:
   - `:root` 블록(143~151행 부근)에 토큰을 추가합니다:
     ```css
     --freeform-topbar-h: 46px;
     --topbar-action-h: 40px;
     ```
   - 아래 5개 하드코딩 `px` 값을 토큰으로 교체합니다:
     - 393행 `min-block-size: 44px;` -> `min-block-size: var(--control-md);`
     - 1135행 `flex: 0 0 46px;` -> `flex: 0 0 var(--freeform-topbar-h);`
     - 1145행 `min-height: 44px;` -> `min-height: var(--control-md);`
     - 1150행 `min-height: 40px;` -> `min-height: var(--topbar-action-h);`
     - 1160행 `gap: 2px;` -> `gap: var(--border-medium);`
4. **`DudufixHudOverlayService.kt`**:
   - 119~120행의 `SimpleDateFormat` 2개를 불변 `java.time.format.DateTimeFormatter.ofPattern("HH:mm", Locale.KOREA)` / `DateTimeFormatter.ofPattern("a h:mm", Locale.KOREA)`로 교체하고, `updateHudTexts()` 655행에서 `ZonedDateTime.now().format(formatter)`를 사용해 부팅 후 시간대 변경이 즉시 반영되게 합니다.
5. **`MediaSessionNotificationService.kt` 및 `CockpitVectors.kt`**:
   - `MediaSessionNotificationService.kt`에서 앱 전체에서 호출처가 없는 `ActiveMediaInfo`, `_mediaInfo`, `mediaInfo`, `currentController`, `refreshActiveSessions`, `togglePlayPause`, `skipNext`, `skipPrevious`를 제거하고 `listenerEnabled`와 `requestYouTubeMusic`만 유지합니다(`onListenerConnected`에서 `_listenerEnabled.value = activeSessions(this) != null`로 설정).
   - `CockpitVectors.kt`에서 미사용 아이콘 프로퍼티(`Swap`, `Music`, `Navigation`, `Thermometer`, `WeatherSun`, `WeatherCloud`, `WeatherRain`, `Play`, `Pause`, `SkipPrev`, `SkipNext`, `Overlay`)를 제거하고 사용 중인 `SplitPane`, `Bluetooth`, `AlertTriangle`, `Refresh`만 남깁니다.
6. **`README.md`**:
   - 7행·33행·52행의 최신 릴리스 안내를 `1.0.9-fyt7862s(빌드 11)`에 맞게 갱신합니다.
   - 9행의 로컬 사설망 IP 링크(`http://192.168.0.50:8888/...`)를 제거하고 저장소 내 프리뷰 파일(`preview/gallery.html`, `preview/index.html`) 기준으로 정리합니다.

---

## 10. 최종 검증 체크리스트 (필수 실행)

모든 수정을 마친 뒤 아래 명령을 순서대로 실행해 전부 종료 코드 `0`으로 통과해야 완료입니다.

```bash
./gradlew testDebugUnitTest --rerun-tasks lintDebug assembleDebug
bash -n scripts/publish-github-ota.sh scripts/verify-ota-signer.sh scripts/grant-fyt-permissions.sh
```

디자인 시스템 게이트 스크립트가 설치된 환경이라면 아래 명령도 모두 통과해야 합니다:

```bash
KIT=/home/puyen/.gemini/config/plugins/ux-ui-agent-skills/scripts
if [ -d "$KIT" ]; then
  python3 "$KIT/check_no_emoji.py" app/src preview tokens scripts .github/workflows README.md RELEASE_CHECKLIST.md CODE_REVIEW_FIXES.md
  python3 "$KIT/validate_tokens.py" tokens
  python3 "$KIT/validate_contrast.py" tokens/colors.json
  python3 "$KIT/lint_native_select.py" preview
  python3 "$KIT/lint_hardcodes.py" preview
fi
```

### 완료 기준
- `./gradlew testDebugUnitTest --rerun-tasks`: 기존 82개 + 신규 회귀 테스트 전부 통과 (실패 0, 오류 0).
- `./gradlew lintDebug assembleDebug`: 빌드 및 Lint 오류 0.
- `bash -n scripts/*.sh`: 문법 오류 0.
- `check_no_emoji.py`: 이모지 0건.
- `lint_hardcodes.py preview`: 하드코딩 값 0건.
