(function () {
  const root = document.documentElement;
  const drivingSimStage = document.getElementById("driving-sim-stage");
  const hudToggleBtn = document.getElementById("hud-toggle-btn");
  const diagnosticsBtn = document.getElementById("diagnostics-toggle-btn");
  const closeDiagnosticsBtn = document.getElementById("close-diagnostics-btn");
  const diagnosticsPanel = document.getElementById("diagnostics-panel");
  const settingsCategoryButtons = Array.from(document.querySelectorAll("[data-settings-category]"));
  const previewTools = document.getElementById("preview-tools");

  const cockpitTelemetry = document.getElementById("cockpit-telemetry");
  const telemetryValues = document.getElementById("telemetry-values");
  const clockEl = document.getElementById("hud-clock");
  const weatherTempEl = document.getElementById("hud-weather-temp");
  const weatherRefreshBtn = document.getElementById("weather-refresh-btn");
  const weatherCityEl = document.getElementById("weather-city");
  const weatherCities = document.getElementById("weather-cities");
  const clockFormatSwitch = document.getElementById("clock-format-switch");
  const weatherStatusEl = document.getElementById("weather-location-status");

  const coolantReading = document.getElementById("hud-coolant");
  const coolantTest = document.getElementById("hud-coolant-test");
  const coolantTempEl = document.getElementById("hud-coolant-temp");
  const obdVoltageEl = document.getElementById("hud-obd-voltage");

  const ratioToggleBtn = document.getElementById("ratio-toggle-btn");
  const ratioDialog = document.getElementById("ratio-dialog");
  const ratioDialogMessage = document.getElementById("ratio-dialog-message");
  const ratioConfirmBtn = document.getElementById("ratio-confirm-btn");
  const pipBasicMode = document.getElementById("pip-basic-mode");
  const pipTestMode = document.getElementById("pip-test-mode");
  const testLastFailure = document.getElementById("test-last-failure");
  const pipModeStatus = document.getElementById("pip-mode-status");
  const swapPanesBtn = document.getElementById("swap-panes-btn");
  const pipModeButtons = document.querySelectorAll(".pip-mode-btn");
  const launchDualBtn = document.getElementById("launch-dual-pip-btn");
  const relayoutPipBtn = document.getElementById("relayout-pip-btn");
  const pipFailureBtn = document.getElementById("pip-failure-btn");
  const pipLaunchStatus = document.getElementById("pip-launch-status");
  const pipLaunchError = document.getElementById("pip-launch-error");
  const pipLaunchProgress = document.getElementById("pip-launch-progress");
  const pipRecoveryActions = document.getElementById("pip-recovery-actions");
  const pipStatusSettingsBtn = document.getElementById("pip-status-settings-btn");
  const simMapAppName = document.getElementById("sim-map-app-name");
  const simMapDestination = document.getElementById("sim-map-destination");
  const simMapRouteStatus = document.getElementById("sim-map-route-status");

  const simPrevTrackBtn = document.getElementById("sim-prev-track-btn");
  const simPlayPauseBtn = document.getElementById("sim-play-pause-btn");
  const simNextTrackBtn = document.getElementById("sim-next-track-btn");
  const simTrackTitle = document.getElementById("sim-track-title");
  const simTrackArtist = document.getElementById("sim-track-artist");
  const simTrackProgress = document.getElementById("sim-track-progress");
  const simTrackElapsed = document.getElementById("sim-track-elapsed");
  const simTrackDuration = document.getElementById("sim-track-duration");
  const simTrackQueue = document.getElementById("sim-track-queue");

  const simObdBtns = Array.from(document.querySelectorAll(".sim-obd-btn"));
  const obdConnectBtns = Array.from(document.querySelectorAll(".obd-connect-btn"));
  const obdScanBtn = document.getElementById("obd-scan-btn");
  const obdTestStopBtn = document.getElementById("obd-test-stop-btn");
  const obdDeviceList = document.getElementById("obd-device-list");
  const obdScanStatus = document.getElementById("obd-scan-status");
  const obdConnectionState = document.getElementById("obd-connection-state");
  const obdConnectedDevice = document.getElementById("obd-connected-device");
  const obdModeOptions = document.getElementById("obd-mode-options");
  const openObdDiagnosticsBtn = document.getElementById("open-obd-diagnostics-btn");
  const obdDiagnostics = document.getElementById("obd-diagnostics");
  const obdDtcStatus = document.getElementById("obd-dtc-status");
  const obdDtcCode = document.getElementById("obd-dtc-code");
  const obdDtcRead = document.getElementById("obd-dtc-read");
  const obdDtcClear = document.getElementById("obd-dtc-clear");
  const obdDtcClearDialog = document.getElementById("obd-dtc-clear-dialog");

  const leftPkgInput = document.getElementById("left-pkg-input");
  const rightPkgInput = document.getElementById("right-pkg-input");

  const disconnectModal = document.getElementById("disconnect-modal");
  const openDisconnectBtn = document.getElementById("open-disconnect-modal-btn");
  const cancelDisconnectBtn = document.getElementById("cancel-disconnect-btn");
  const confirmDisconnectBtn = document.getElementById("confirm-disconnect-btn");

  const tracks = [
    { title: "Night Drive Telemetry", artist: "Blue Hour", elapsed: 134, duration: 248 },
    { title: "Seoul Expressway 88", artist: "Blue Hour", elapsed: 0, duration: 222 },
    { title: "Midnight Horizon", artist: "Blue Hour", elapsed: 0, duration: 259 }
  ];
  let trackIndex = 0;
  let isPlaying = true;
  const locationAvailable = window.isSecureContext && Boolean(navigator.geolocation);
  let fallbackCity = weatherCities.querySelector('[aria-pressed="true"]');
  let useLocation = false;
  let weatherRequest = 0;
  const freeformError = "좌측 앱이 지정된 자유창에 열리지 않았습니다. FYT 자유창 설정과 재부팅 여부를 확인하세요.";
  const initialView = new URLSearchParams(window.location.search).get("view");
  let pipError = initialView === "error" ? freeformError : "";
  let arranging = false;
  let pipRatio = "50-50";
  let pipMode = "freeform";
  let lastTriggerEl = null;
  let leftPackage = leftPkgInput.value;
  let rightPackage = rightPkgInput.value;
  let connectedObd = null;
  let testCoolantTemp = null;
  let obdDtcResult = null;

  function getBrowserLocation() {
    return new Promise(function (resolve, reject) {
      navigator.geolocation.getCurrentPosition(resolve, reject, {
        enableHighAccuracy: true,
        maximumAge: 300000,
        timeout: 7000
      });
    });
  }

  async function refreshWeather() {
    const request = ++weatherRequest;
    const city = fallbackCity.textContent;
    weatherStatusEl.textContent = useLocation ? "현재 위치 확인 중" : city + " 기온 조회 중";
    let position;
    let locationError = "";
    if (useLocation) {
      try {
        position = await getBrowserLocation();
      } catch (error) {
        locationError = error.code === 1 ? "위치 권한 없음" : "위치 미수신";
      }
    }
    if (request !== weatherRequest) return;

    const latitude = position ? position.coords.latitude.toFixed(2) : fallbackCity.dataset.latitude;
    const longitude = position ? position.coords.longitude.toFixed(2) : fallbackCity.dataset.longitude;
    const source = position ? "현위치 기준" : city + " 기준";
    const endpoint = new URL("https://api.open-meteo.com/v1/forecast");
    endpoint.search = new URLSearchParams({ latitude, longitude, current: "temperature_2m" });
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 6000);
    try {
      const response = await fetch(endpoint, { signal: controller.signal });
      if (!response.ok) throw new Error("Weather request failed");
      const data = await response.json();
      const temperature = data.current?.temperature_2m;
      if (!Number.isFinite(temperature)) throw new Error("Temperature unavailable");
      if (request !== weatherRequest) return;

      const rounded = Math.round(temperature);
      weatherCityEl.textContent = position ? "현위치" : city;
      weatherTempEl.textContent = rounded + "°C";
      weatherTempEl.title = "외기 온도 · " + source;
      weatherStatusEl.textContent = locationError ? locationError + " · 대체 도시 사용" : (position ? source : "");
    } catch {
      if (request !== weatherRequest) return;
      weatherTempEl.textContent = "--°C";
      weatherTempEl.title = "외기 온도 · 조회 실패";
      weatherStatusEl.textContent = "기온 조회 실패. 다시 조회해 주세요.";
    } finally {
      clearTimeout(timeout);
    }
  }

  function updateObd() {
    const temp = testCoolantTemp ?? (connectedObd ? 88 : null);
    const isTesting = testCoolantTemp !== null;
    coolantTempEl.textContent = temp === null ? "--°C" : temp + "°C";
    coolantReading.dataset.hasReading = String(temp !== null);
    coolantReading.title = isTesting ? "냉각수 온도 · 테스트 중" : "냉각수 온도";
    coolantTest.hidden = !isTesting;
    obdVoltageEl.textContent = connectedObd ? "14.2 V" : "-- V";
    const scanning = obdScanBtn.getAttribute("aria-busy") === "true";
    obdConnectionState.textContent = scanning ? "검색 중" : connectedObd ? "연결됨" : "미연결";
    obdTestStopBtn.hidden = !isTesting;
    obdConnectedDevice.textContent = connectedObd ? " · " + connectedObd.name + " · " + connectedObd.protocol : "";
    openDisconnectBtn.hidden = !connectedObd;
    simObdBtns.forEach(function (btn) {
      btn.setAttribute("aria-pressed", String(Number(btn.dataset.temp) === testCoolantTemp));
    });
    updateObdDiagnosis();
  }

  function canReadObdDiagnosis() {
    return connectedObd !== null && !obdModeOptions.querySelector('[data-mode="simulation"][aria-pressed="true"]');
  }

  function updateObdDiagnosis() {
    if (!obdDiagnostics) return;
    const canRead = canReadObdDiagnosis();
    if (!canRead) obdDtcResult = null;
    const code = obdDtcResult?.code;
    obdDtcRead.disabled = !canRead;
    obdDtcClear.disabled = !canRead || !code;
    obdDtcCode.hidden = !code;
    obdDtcCode.textContent = code || "";
    if (!connectedObd) {
      obdDtcStatus.textContent = "OBD 연결·수온 테스트에서 예시 기기를 연결한 뒤 조회하세요.";
    } else if (!canRead) {
      obdDtcStatus.textContent = "OBD 연결 모드를 선택하면 예시 코드를 조회할 수 있습니다.";
    } else if (obdDtcResult === null) {
      obdDtcStatus.textContent = "웹 미리보기에서는 예시 코드를 조회합니다.";
    } else if (code) {
      obdDtcStatus.textContent = "저장된 예시 고장코드 1개";
    } else {
      obdDtcStatus.textContent = obdDtcResult.afterClear
        ? "소거 후 조회에서 저장된 예시 코드가 없습니다."
        : "저장된 예시 고장코드가 없습니다.";
    }
  }

  function updateClock() {
    const now = new Date();
    if (clockFormatSwitch.checked) {
      const hh = String(now.getHours()).padStart(2, "0");
      const mm = String(now.getMinutes()).padStart(2, "0");
      clockEl.textContent = hh + ":" + mm;
    } else {
      clockEl.textContent = new Intl.DateTimeFormat("ko-KR", {
        hour: "numeric", minute: "2-digit", hour12: true
      }).format(now);
    }
    clockEl.dateTime = now.toISOString();
  }
  updateClock();
  setInterval(updateClock, 15000);
  clockFormatSwitch.addEventListener("change", updateClock);
  updateObd();
  refreshWeather();
  setInterval(refreshWeather, 15 * 60 * 1000);

  function updateStage() {
    const settingsOpen = !diagnosticsPanel.hidden;
    const drivingVisible = !arranging && !pipError && !settingsOpen;
    drivingSimStage.hidden = !drivingVisible;
    cockpitTelemetry.hidden = !drivingVisible && !settingsOpen;
    telemetryValues.hidden = drivingVisible && hudToggleBtn.getAttribute("aria-pressed") === "false";
    diagnosticsBtn.hidden = settingsOpen;
    relayoutPipBtn.hidden = settingsOpen || pipMode === "system";
    pipLaunchStatus.hidden = drivingVisible || settingsOpen;
    pipLaunchProgress.hidden = !arranging;
    pipRecoveryActions.hidden = arranging;
    pipStatusSettingsBtn.textContent = pipError ? "배치 설정" : "설정";
    pipLaunchError.hidden = !pipError;
    pipLaunchError.textContent = pipError;
    testLastFailure.hidden = !pipError;
    testLastFailure.textContent = pipError;
    previewTools.hidden = drivingVisible;
    root.dataset.view = drivingVisible ? "driving" : settingsOpen ? "settings" : "status";
  }

  updateStage();

  hudToggleBtn.addEventListener("click", function () {
    const pressed = hudToggleBtn.getAttribute("aria-pressed") === "true";
    const next = !pressed;
    hudToggleBtn.setAttribute("aria-pressed", String(next));
    updateStage();
    hudToggleBtn.textContent = next ? "주행 HUD 켜짐" : "주행 HUD 꺼짐";
  });

  function setDiagnosticsOpen(open) {
    diagnosticsPanel.hidden = !open;
    diagnosticsBtn.setAttribute("aria-expanded", String(open));
    updateStage();
  }

  function setSettingsCategory(category) {
    settingsCategoryButtons.forEach(button => {
      const selected = button.dataset.settingsCategory === category;
      button.setAttribute("aria-pressed", String(selected));
      document.getElementById(button.getAttribute("aria-controls")).hidden = !selected;
    });
  }

  function openDiagnostics(category) {
    setSettingsCategory(category);
    setDiagnosticsOpen(true);
    closeDiagnosticsBtn.focus();
    window.scrollTo(0, 0);
  }

  function showObdDiagnosis() {
    obdDiagnostics.open = true;
    obdDiagnostics.scrollIntoView({ block: "center" });
    obdDiagnostics.querySelector("summary").focus({ preventScroll: true });
  }

  openObdDiagnosticsBtn?.addEventListener("click", function () {
    if (!connectedObd) document.getElementById("obd-test-settings").open = true;
    showObdDiagnosis();
  });

  settingsCategoryButtons.forEach(button => {
    button.addEventListener("click", () => setSettingsCategory(button.dataset.settingsCategory));
  });
  diagnosticsBtn.addEventListener("click", () => openDiagnostics("pip"));
  pipStatusSettingsBtn.addEventListener("click", () => openDiagnostics("pip"));
  closeDiagnosticsBtn.addEventListener("click", () => previewPipLaunch());

  const adbCommand = "adb shell pm grant com.dudufix.cockpit android.permission.WRITE_SECURE_SETTINGS";
  const permissionStatus = document.getElementById("permission-status");
  document.getElementById("adb-share-preview").addEventListener("click", () => {
    permissionStatus.textContent = "Android 앱에서 블루투스 기기 선택 화면이 열립니다.";
  });
  document.getElementById("adb-copy-preview").addEventListener("click", async () => {
    try {
      await navigator.clipboard.writeText(adbCommand);
      permissionStatus.textContent = "ADB 명령을 복사했습니다.";
    } catch {
      permissionStatus.textContent = adbCommand;
    }
  });

  const wakeWordForm = document.getElementById("wake-word-form");
  const wakeWordInput = document.getElementById("wake-word-input");
  const wakeWordResponse = document.getElementById("wake-word-response");
  const wakeToggle = document.getElementById("voice-wake-toggle");
  const voiceTestBtn = document.getElementById("voice-test-btn");
  const wakeWord = /^(?:재미\s*나이|제미\s*나이)[\s,，>.!?。！？]*/;
  const volumeStep = 10;
  const naverMapPackage = "com.nhn.android.nmap";
  const googleMapPackage = "com.google.android.apps.maps";
  const initialMapDestination = simMapDestination.textContent;
  const initialMapStatus = simMapRouteStatus.textContent;
  let previewMusicVolume = 40;
  let previewHomeCoordinates = null;
  let wakeTimer = null;
  function closeWakeWindow() {
    if (wakeTimer !== null) clearTimeout(wakeTimer);
    wakeTimer = null;
  }

  wakeToggle.addEventListener("change", function () {
    closeWakeWindow();
    voiceTestBtn.hidden = wakeToggle.checked;
    wakeWordForm.hidden = !wakeToggle.checked;
    wakeWordResponse.textContent = wakeToggle.checked ? "‘재미나이’ 호출 대기 중" : "";
  });

  voiceTestBtn.addEventListener("click", function () {
    wakeWordForm.hidden = false;
    wakeWordInput.focus();
  });

  function parseKoreanVolume(text) {
    if (/^-?\d+$/.test(text)) return Number(text);
    if (["영", "공", "빵"].includes(text)) return 0;
    if (["백", "일백"].includes(text)) return 100;
    const digits = "일이삼사오육칠팔구";
    const sino = text.match(/^([일이삼사오육칠팔구])?십([일이삼사오육칠팔구])?$/);
    if (sino) return (sino[1] ? digits.indexOf(sino[1]) + 1 : 1) * 10 + (sino[2] ? digits.indexOf(sino[2]) + 1 : 0);
    if (text.length === 1 && digits.includes(text)) return digits.indexOf(text) + 1;
    const units = ["하나", "둘", "셋", "넷", "다섯", "여섯", "일곱", "여덟", "아홉"];
    if (units.includes(text)) return units.indexOf(text) + 1;
    const shortened = ["한", "두", "세", "네"];
    if (shortened.includes(text)) return shortened.indexOf(text) + 1;
    if (text === "스무") return 20;
    const tens = ["열", "스물", "서른", "마흔", "쉰", "예순", "일흔", "여든", "아흔"];
    const index = tens.findIndex(tensWord => text.startsWith(tensWord));
    if (index < 0) return null;
    const suffix = text.slice(tens[index].length);
    const unit = units.includes(suffix) ? units.indexOf(suffix) : shortened.indexOf(suffix);
    return suffix && unit < 0 ? null : (index + 1) * 10 + unit + 1;
  }

  function handleVolumeCommand(command) {
    const volumePrefix = /^(?:음악|미디어)?(?:볼륨|소리)(?:을|를)?(?:좀)?/;
    if (!volumePrefix.test(command)) return null;
    const request = command.replace(volumePrefix, "");

    const level = request.match(/^(-?\d+|[가-힣]+?)(?:%|퍼센트|프로)?(?:으?로)?(?:해줘|해주세요|해|설정해줘|설정해주세요|설정해|맞춰줘|맞춰주세요|맞춰|줘|주세요)?$/);
    const value = level ? parseKoreanVolume(level[1]) : null;
    if (value !== null) {
      if (value < 0 || value > 100) return "볼륨을 0%에서 100% 사이로 입력해 주세요.";
      previewMusicVolume = value;
      return "음악 볼륨을 " + previewMusicVolume + "%로 설정했습니다.";
    }

    let step = 0;
    if (/^(?:올려|높여|키워)(?:줘|주세요)?$/.test(request)) step = volumeStep;
    else if (/^(?:내려|낮춰|줄여)(?:줘|주세요)?$/.test(request)) step = -volumeStep;

    if (step === 0) return request ? null : "현재 음악 볼륨은 " + previewMusicVolume + "%입니다.";
    const next = Math.max(0, Math.min(100, previewMusicVolume + step));
    if (next === previewMusicVolume) return "음악 볼륨은 이미 " + next + "%입니다.";
    previewMusicVolume = next;
    return "음악 볼륨을 " + next + "%로 " + (step > 0 ? "올렸습니다." : "내렸습니다.");
  }

  function voiceMapPackage() {
    return [rightPackage, leftPackage].find(
      packageName => packageName === naverMapPackage || packageName === googleMapPackage
    );
  }

  function mapSupportsHome(packageName, home) {
    const [latitude, longitude] = home;
    return packageName !== naverMapPackage || (latitude >= 31.43 && latitude <= 44.35 && longitude >= 122.37 && longitude <= 132);
  }

  function handleNavigationCommand(command) {
    const home = /^(?:우리)?집(?:으로|에|까지)(?:가는길)?(?:안내|길안내|길찾기)(?:해|해줘|해주세요|줘|주세요)?$/;
    if (!home.test(command)) {
      const otherDestination = /^.+(?:으로|로|에|까지)(?:안내|길안내|길찾기)(?:해줘|해주세요|줘|주세요)?$/;
      return otherDestination.test(command) ? "음성 길안내는 ‘집으로 안내’를 지원합니다." : null;
    }
    const map = voiceMapPackage();
    if (!map) return "분할 앱에서 네이버지도 또는 Google 지도를 지정해 주세요.";
    if (!previewHomeCoordinates) return "설정에서 집 좌표를 저장해 주세요.";
    if (!mapSupportsHome(map, previewHomeCoordinates)) return "네이버지도가 지원하는 범위의 집 좌표를 저장해 주세요.";
    const mapName = map === googleMapPackage ? "Google 지도" : "네이버지도";
    simMapDestination.textContent = "집(예시)";
    simMapRouteStatus.textContent = "길안내 미리보기";
    return mapName + "에서 집으로 가는 길안내를 미리 보여드릴게요.";
  }

  function handleMusicCommand(command) {
    if (/^(?:(?:음악|노래)(?:을|를)?)?(?:재생|틀어|계속재생)(?:해줘|해주세요|줘|주세요)?$/.test(command)) {
      setPlayback(true);
      return "음악을 재생합니다.";
    }
    if (/^(?:(?:음악|노래)(?:을|를)?)?(?:일시정지|정지|멈춰)(?:해줘|해주세요|줘|주세요)?$/.test(command)) {
      setPlayback(false);
      return "음악을 일시정지했습니다.";
    }
    const track = command.match(/^(다음|이전)곡(?:으로)?(?:(?:넘겨|틀어|재생)(?:해줘|해주세요|줘|주세요)?)?$/);
    if (!track) return null;
    skipTrack(track[1] === "다음" ? 1 : -1);
    return tracks[trackIndex].title + (isPlaying ? " 곡을 재생합니다." : " 곡으로 이동했습니다.");
  }

  function respondToVoicePreview(response) {
    wakeWordResponse.textContent = response;
    const speech = window.speechSynthesis;
    const voice = speech?.getVoices().find(option => /^ko(?:[-_]|$)/i.test(option.lang));
    if (voice && window.SpeechSynthesisUtterance) {
      const utterance = new SpeechSynthesisUtterance(response);
      utterance.voice = voice;
      utterance.lang = voice.lang;
      speech.cancel();
      speech.speak(utterance);
    }
  }

  wakeWordForm.addEventListener("submit", function (event) {
    event.preventDefault();
    const text = wakeWordInput.value.normalize("NFKC").trim().replace(/[.!?。！？]+$/, "").trimEnd();
    const command = text.replace(wakeWord, "").replace(/\s+/g, "");
    const isWake = text.length > 0 && command.length === 0;
    const wakeEnabled = wakeToggle.checked;
    let response;
    if (isWake) {
      if (wakeEnabled) {
        closeWakeWindow();
        wakeTimer = setTimeout(function () {
          wakeTimer = null;
          wakeWordResponse.textContent = "명령을 듣지 못했습니다. · 호출 대기 중";
        }, 8000);
      }
      response = "네, 말씀하세요.";
    } else if (wakeEnabled && wakeTimer === null) {
      response = "먼저 ‘재미나이’를 부르고 안내음을 기다려 주세요.";
    } else {
      closeWakeWindow();
      response = handleVolumeCommand(command) ?? handleMusicCommand(command) ?? handleNavigationCommand(command);
    }
    respondToVoicePreview(response ?? "‘음악 재생’, ‘볼륨 30’, ‘집으로 안내’처럼 입력해 주세요.");
    wakeWordForm.reset();
    wakeWordInput.focus();
  });

  document.getElementById("voice-home-form").addEventListener("submit", function (event) {
    event.preventDefault();
    const input = document.getElementById("voice-home-coordinates");
    const status = document.getElementById("voice-home-status");
    const raw = input.value.trim();
    const parts = raw.split(",").map(part => part.trim());
    const home = parts.map(Number);
    const valid = parts.length === 2 && parts.every(part => /^[+-]?(?:\d+(?:\.\d*)?|\.\d+)(?:[eE][+-]?\d+)?$/.test(part)) &&
      Math.abs(home[0]) <= 90 && Math.abs(home[1]) <= 180;
    if (!raw) {
      previewHomeCoordinates = null;
      status.textContent = "저장한 집 좌표를 지웠습니다.";
    } else if (!valid) {
      status.textContent = "위도와 경도를 쉼표로 구분해 입력해 주세요.";
    } else if (!mapSupportsHome(voiceMapPackage(), home)) {
      status.textContent = "네이버지도가 지원하는 범위의 집 좌표를 저장해 주세요.";
    } else {
      previewHomeCoordinates = home;
      status.textContent = "예시 집 좌표를 저장했습니다.";
    }
  });

  weatherRefreshBtn.addEventListener("click", function () {
    useLocation = locationAvailable;
    refreshWeather();
  });

  function formatTrackTime(seconds) {
    return String(Math.floor(seconds / 60)).padStart(2, "0") + ":" + String(seconds % 60).padStart(2, "0");
  }

  function updateTrack() {
    const track = tracks[trackIndex];
    simTrackTitle.textContent = track.title;
    simTrackArtist.textContent = track.artist;
    simTrackProgress.max = track.duration;
    simTrackProgress.value = track.elapsed;
    simTrackElapsed.textContent = formatTrackTime(track.elapsed);
    simTrackDuration.textContent = formatTrackTime(track.duration);
    simTrackQueue.replaceChildren();
    for (let offset = 1; offset < tracks.length; offset++) {
      const next = tracks[(trackIndex + offset) % tracks.length];
      const row = document.createElement("li");
      const title = document.createElement("span");
      const duration = document.createElement("span");
      row.className = "ytm-queue-item";
      title.textContent = next.title;
      duration.textContent = formatTrackTime(next.duration);
      row.append(title, duration);
      simTrackQueue.append(row);
    }
  }

  function setPlayback(playing) {
    isPlaying = playing;
    const action = isPlaying ? "일시정지" : "재생";
    simPlayPauseBtn.setAttribute("aria-label", action);
    simPlayPauseBtn.textContent = action;
  }

  function togglePlayback() {
    setPlayback(!isPlaying);
  }

  function skipTrack(offset) {
    trackIndex = (trackIndex + offset + tracks.length) % tracks.length;
    updateTrack();
  }

  updateTrack();
  simPlayPauseBtn.addEventListener("click", togglePlayback);
  simPrevTrackBtn.addEventListener("click", () => skipTrack(-1));
  simNextTrackBtn.addEventListener("click", () => skipTrack(1));

  function updatePipLayout() {
    const systemSplit = pipMode === "system";
    const ratioLabel = pipRatio.replace("-", ":");
    root.dataset.pipMode = pipMode;
    drivingSimStage.dataset.ratio = systemSplit ? "50-50" : pipRatio;
    ratioToggleBtn.textContent = "비율 " + ratioLabel;
    ratioToggleBtn.hidden = systemSplit;
    pipModeButtons.forEach(button => {
      button.setAttribute("aria-pressed", String(button.dataset.mode === pipMode));
    });
    const selectedMode = Array.from(pipModeButtons).find(button => button.dataset.mode === pipMode);
    pipBasicMode.textContent = systemSplit ? "Android 시스템 분할 · 분할선에서 비율 조절" : "자유창 PIP";
    pipTestMode.textContent = "현재 선택 · " + selectedMode.textContent;
    pipModeStatus.textContent = selectedMode.textContent + " · 오버레이 권한 허용됨";
  }

  updatePipLayout();
  function nextPipRatio() {
    return pipRatio === "35-65" ? "50-50" : "35-65";
  }

  ratioToggleBtn.addEventListener("click", function () {
    const current = pipRatio.replace("-", ":");
    const next = nextPipRatio().replace("-", ":");
    ratioDialogMessage.textContent = "화면 비율을 " + current + "에서 " + next + "로 변경할까요? 실수 방지를 위해 확인 후 적용됩니다.";
    ratioConfirmBtn.textContent = next + "로 변경";
    ratioDialog.returnValue = "";
    ratioDialog.showModal();
  });

  ratioDialog.addEventListener("close", function () {
    if (ratioDialog.returnValue === "confirm") {
      pipRatio = nextPipRatio();
      updatePipLayout();
    }
  });

  pipModeButtons.forEach(button => {
    button.addEventListener("click", function () {
      pipMode = button.dataset.mode;
      pipError = "";
      updatePipLayout();
      updateStage();
    });
  });

  swapPanesBtn.addEventListener("click", function () {
    [leftPackage, rightPackage] = [rightPackage, leftPackage];
    leftPkgInput.value = leftPackage;
    rightPkgInput.value = rightPackage;
    updatePackagePreview();
  });

  function previewPipLaunch(failureMessage = "") {
    if (arranging) return;
    pipError = "";
    arranging = true;
    setDiagnosticsOpen(false);
    window.scrollTo(0, 0);
    setTimeout(function () {
      arranging = false;
      pipError = failureMessage;
      updateStage();
      (pipError ? launchDualBtn : diagnosticsBtn).focus();
    }, 350);
  }

  launchDualBtn.addEventListener("click", () => previewPipLaunch());
  relayoutPipBtn.addEventListener("click", () => previewPipLaunch());
  document.getElementById("pip-test-run-btn").addEventListener("click", () => previewPipLaunch());
  pipFailureBtn.addEventListener("click", function () {
    const message = pipMode === "system"
      ? "첫 앱이 시스템 분할 화면에 들어가지 못했습니다."
      : freeformError;
    previewPipLaunch(message);
  });

  simObdBtns.forEach(function (btn) {
    btn.addEventListener("click", function () {
      const temp = Number(btn.dataset.temp);
      testCoolantTemp = temp;
      updateObd();
    });
  });

  obdTestStopBtn.addEventListener("click", function () {
    testCoolantTemp = null;
    updateObd();
    obdScanBtn.focus();
  });

  obdScanBtn.addEventListener("click", function () {
    if (obdScanBtn.getAttribute("aria-busy") === "true") return;
    obdScanBtn.setAttribute("aria-busy", "true");
    obdScanBtn.disabled = true;
    obdScanBtn.textContent = "스캔 중...";
    updateObd();
    obdDeviceList.hidden = true;
    obdScanStatus.textContent = "예시 기기를 검색 중입니다.";
    setTimeout(function () {
      obdScanBtn.removeAttribute("aria-busy");
      obdScanBtn.disabled = false;
      obdScanBtn.textContent = "DUDU OBD 검색";
      updateObd();
      obdDeviceList.hidden = false;
      obdScanStatus.textContent = "연결할 기기를 선택하세요.";
    }, 400);
  });

  obdConnectBtns.forEach(function (button) {
    button.addEventListener("click", function () {
      connectedObd = { name: button.dataset.name, protocol: button.dataset.protocol, sampleCode: "P0133" };
      testCoolantTemp = null;
      obdDtcResult = null;
      obdDeviceList.hidden = true;
      obdScanStatus.textContent = "";
      updateObd();
      obdScanBtn.focus();
    });
  });

  obdDtcRead?.addEventListener("click", function () {
    if (!canReadObdDiagnosis()) return;
    obdDtcResult = { code: connectedObd.sampleCode, afterClear: false };
    updateObdDiagnosis();
  });

  obdDtcClear?.addEventListener("click", function () {
    obdDtcClearDialog.returnValue = "";
    obdDtcClearDialog.showModal();
  });

  obdDtcClearDialog?.addEventListener("close", function () {
    if (obdDtcClearDialog.returnValue !== "confirm" || !canReadObdDiagnosis()) return;
    connectedObd.sampleCode = "";
    obdDtcResult = { code: "", afterClear: true };
    updateObdDiagnosis();
    obdDtcRead.focus();
  });


  const packageForm = document.getElementById("split-package-form");
  const packageSaveButton = packageForm.querySelector('button[type="submit"]');
  const packageStatus = document.getElementById("split-package-status");

  function updatePackagePreview() {
    const mapNames = { [naverMapPackage]: "네이버지도", [googleMapPackage]: "Google 지도" };
    drivingSimStage.dataset.swapped = String(Boolean(mapNames[leftPackage]));
    simMapAppName.textContent = mapNames[voiceMapPackage()] || rightPackage;
    simMapDestination.textContent = initialMapDestination;
    simMapRouteStatus.textContent = initialMapStatus;
    validatePackageDraft();
  }

  function validatePackageDraft() {
    const left = leftPkgInput.value.trim();
    const right = rightPkgInput.value.trim();
    leftPkgInput.setAttribute("aria-invalid", String(!left));
    rightPkgInput.setAttribute("aria-invalid", String(!right));
    packageSaveButton.disabled = !left || !right || left === right;
    packageStatus.textContent = left && left === right ? "서로 다른 좌우 앱을 지정해 주세요." : "";
  }

  packageForm.addEventListener("input", validatePackageDraft);
  packageForm.addEventListener("submit", function (event) {
    event.preventDefault();
    if (packageSaveButton.disabled) return;
    leftPackage = leftPkgInput.value.trim();
    rightPackage = rightPkgInput.value.trim();
    updatePackagePreview();
    packageStatus.textContent = "좌우 앱 패키지를 저장했습니다.";
  });
  updatePackagePreview();

  function wireChoices(group, onSelect) {
    const buttons = Array.from(group.querySelectorAll("button[aria-pressed]"));
    buttons.forEach(button => {
      button.addEventListener("click", function () {
        buttons.forEach(option => option.setAttribute("aria-pressed", String(option === button)));
        onSelect?.(button);
      });
    });
  }

  wireChoices(weatherCities, function (button) {
    fallbackCity = button;
    weatherCityEl.textContent = button.textContent;
    useLocation = false;
    refreshWeather();
  });
  wireChoices(obdModeOptions, updateObdDiagnosis);

  const headlightStatus = document.getElementById("headlight-status");
  const systemNightPreview = document.getElementById("system-night-preview");
  const mapNightSync = document.getElementById("map-night-sync");
  const fytBrightnessSwitch = document.getElementById("fyt-brightness-switch");
  const mapWindow = document.querySelector(".driving-window-nav");
  const previewBrightness = 115;
  const defaultSystemNight = true;
  let themeMode = "auto";
  let simulatedHeadlights = "sensor";
  let threshold = 115;
  let dimmer = 0;

  function updateHeadlightPreview() {
    const brightnessNight = fytBrightnessSwitch.checked ? previewBrightness <= threshold : null;
    const simulatedNight = simulatedHeadlights === "sensor" ? null : simulatedHeadlights === "on";
    const headlightsNight = simulatedNight ?? brightnessNight;
    const night = themeMode === "dark" || (themeMode === "auto" && (headlightsNight ?? defaultSystemNight));
    const requestedSystemNight = mapNightSync.checked ? headlightsNight : null;
    const systemNight = requestedSystemNight ?? defaultSystemNight;
    root.dataset.theme = night ? "dark" : "light";
    mapWindow.dataset.theme = systemNight ? "dark" : "light";
    drivingSimStage.style.setProperty("--preview-dimmer", night ? dimmer / 100 : 0);
    const source = simulatedHeadlights === "sensor" ? "미리보기" : "미등 " + (simulatedHeadlights === "on" ? "켜짐" : "꺼짐") + " 테스트";
    headlightStatus.textContent = "현재 감지: " + source + " · 화면 밝기 " + previewBrightness + "/255 (미등 기준 <= " + threshold + ")";
    const syncStatus = !mapNightSync.checked ? "연동 꺼짐"
      : requestedSystemNight === null ? "FYT 밝기 감지 또는 미등 테스트 필요"
      : "감지 결과와 일치";
    systemNightPreview.textContent = "Android 테마 예시: " + (systemNight ? "야간" : "주간") + " · " + syncStatus;
  }

  updateHeadlightPreview();
  mapNightSync.addEventListener("change", updateHeadlightPreview);
  fytBrightnessSwitch.addEventListener("change", updateHeadlightPreview);
  wireChoices(document.getElementById("theme-options"), function (button) {
    themeMode = button.dataset.themeMode;
    updateHeadlightPreview();
  });
  document.querySelectorAll("button[data-headlights]").forEach(button => {
    button.addEventListener("click", function () {
      simulatedHeadlights = button.dataset.headlights;
      updateHeadlightPreview();
    });
  });
  wireChoices(document.getElementById("brightness-options"), function (button) {
    threshold = Number(button.dataset.threshold);
    updateHeadlightPreview();
  });
  wireChoices(document.getElementById("dimmer-options"), function (button) {
    dimmer = Number(button.dataset.dimmer);
    updateHeadlightPreview();
  });

  document.getElementById("permission-controls").addEventListener("click", function (event) {
    if (event.target.closest("button")) permissionStatus.textContent = "권한은 Android 기기 설정에서 확인하거나 변경할 수 있습니다.";
  });

  const otaForm = document.getElementById("ota-form");
  const otaUrl = document.getElementById("ota-url");
  const otaStatus = document.getElementById("ota-status");

  function validateOtaAddress() {
    const valid = /^https?:\/\//i.test(otaUrl.value.trim()) && otaUrl.validity.valid;
    otaUrl.setAttribute("aria-invalid", String(!valid));
    if (!valid) otaStatus.textContent = "http 또는 https 로 시작하는 올바른 OTA 서버 주소를 입력해 주세요.";
    return valid;
  }

  otaForm.addEventListener("submit", function (event) {
    event.preventDefault();
    if (validateOtaAddress()) otaStatus.textContent = "미리보기에서 주소를 확인했습니다.";
  });
  document.getElementById("ota-reset-btn").addEventListener("click", function () {
    otaUrl.value = otaUrl.defaultValue;
    otaUrl.removeAttribute("aria-invalid");
    otaStatus.textContent = "기본 OTA 주소로 복원했습니다.";
  });
  document.getElementById("ota-check-btn").addEventListener("click", function () {
    if (validateOtaAddress()) otaStatus.textContent = "기기에서 OTA 업데이트를 확인할 수 있습니다.";
  });
  document.getElementById("ota-install-btn").addEventListener("click", function () {
    if (validateOtaAddress()) otaStatus.textContent = "다운로드와 설치는 Android 기기에서 진행합니다.";
  });

  // Accessible destructive confirmation modal with focus trap
  const cockpitShell = document.querySelector(".cockpit-shell");

  function openDisconnectModal() {
    lastTriggerEl = document.activeElement;
    if (cockpitShell) cockpitShell.inert = true;
    disconnectModal.hidden = false;
    cancelDisconnectBtn.focus();
  }

  function closeDisconnectModal() {
    disconnectModal.hidden = true;
    if (cockpitShell) cockpitShell.inert = false;
    (lastTriggerEl?.hidden ? obdScanBtn : lastTriggerEl)?.focus();
  }

  openDisconnectBtn.addEventListener("click", openDisconnectModal);
  cancelDisconnectBtn.addEventListener("click", closeDisconnectModal);
  confirmDisconnectBtn.addEventListener("click", function () {
    connectedObd = null;
    testCoolantTemp = null;
    updateObd();
    closeDisconnectModal();
  });

  document.addEventListener("keydown", function (e) {
    if (disconnectModal.hidden) return;
    if (e.key === "Escape") {
      e.preventDefault();
      closeDisconnectModal();
      return;
    }
    if (e.key === "Tab") {
      const focusables = [cancelDisconnectBtn, confirmDisconnectBtn];
      const idx = focusables.indexOf(document.activeElement);
      if (idx < 0) {
        e.preventDefault();
        (e.shiftKey ? focusables[focusables.length - 1] : focusables[0]).focus();
      } else if (e.shiftKey) {
        if (idx === 0) {
          e.preventDefault();
          focusables[focusables.length - 1].focus();
        }
      } else if (idx === focusables.length - 1) {
        e.preventDefault();
        focusables[0].focus();
      }
    }
  });

  if (initialView === "settings") {
    const category = new URLSearchParams(window.location.search).get("category");
    const showObd = window.location.hash === "#obd-diagnostics";
    const matchingCategory = settingsCategoryButtons.find(button => button.dataset.settingsCategory === category);
    openDiagnostics(showObd ? "obd" : matchingCategory?.dataset.settingsCategory ?? "pip");
    if (showObd) showObdDiagnosis();
  }
})();
