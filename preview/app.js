(function () {
  const root = document.documentElement;
  const drivingViewBtn = document.getElementById("driving-view-toggle-btn");
  const drivingSimStage = document.getElementById("driving-sim-stage");
  const headlightSimBtn = document.getElementById("headlight-sim-btn");
  const hudToggleBtn = document.getElementById("hud-toggle-btn");
  const diagnosticsBtn = document.getElementById("diagnostics-toggle-btn");
  const closeDiagnosticsBtn = document.getElementById("close-diagnostics-btn");
  const diagnosticsPanel = document.getElementById("diagnostics-panel");
  const advancedSettings = document.getElementById("advanced-settings");
  const voicePreview = document.getElementById("voice-preview");
  const obdSettings = document.getElementById("obd-settings");
  const previewTools = document.getElementById("preview-tools");

  const telemetryValues = document.getElementById("telemetry-values");
  const clockEl = document.getElementById("hud-clock");
  const weatherTempEl = document.getElementById("hud-weather-temp");
  const weatherRefreshBtn = document.getElementById("weather-refresh-btn");
  const weatherStatusEl = document.getElementById("weather-location-status");
  const weatherLocationNote = document.getElementById("weather-location-note");

  const coolantReading = document.getElementById("hud-coolant");
  const coolantTest = document.getElementById("hud-coolant-test");
  const coolantTempEl = document.getElementById("hud-coolant-temp");

  const pipStage = document.getElementById("pip-stage");
  const ratioToggleBtn = document.getElementById("ratio-toggle-btn");
  const swapPanesBtn = document.getElementById("swap-panes-btn");
  const leftPaneTitle = document.getElementById("left-pane-title");
  const rightPaneTitle = document.getElementById("right-pane-title");
  const launchDualBtn = document.getElementById("launch-dual-pip-btn");
  const launchNavBtn = document.getElementById("launch-nav-only-btn");
  const launchStatusText = document.getElementById("launch-status-text");
  const simMapAppName = document.getElementById("sim-map-app-name");
  const simMapDestination = document.getElementById("sim-map-destination");
  const simMapRouteStatus = document.getElementById("sim-map-route-status");

  const playPauseBtn = document.getElementById("play-pause-btn");
  const playPauseText = document.getElementById("play-pause-text");
  const playPauseShape = document.getElementById("play-pause-shape");
  const mediaPlayBadge = document.getElementById("media-play-badge");
  const prevTrackBtn = document.getElementById("prev-track-btn");
  const nextTrackBtn = document.getElementById("next-track-btn");
  const trackTitleEl = document.getElementById("track-title");
  const trackArtistEl = document.getElementById("track-artist");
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
  const obdDeviceList = document.getElementById("obd-device-list");
  const obdScanStatus = document.getElementById("obd-scan-status");
  const obdConnectionState = document.getElementById("obd-connection-state");
  const obdConnectedDevice = document.getElementById("obd-connected-device");
  const cityTrigger = document.getElementById("city-listbox-trigger");
  const cityListbox = document.getElementById("city-listbox");
  const cityOptions = Array.from(document.querySelectorAll(".listbox-option"));

  const leftPkgInput = document.getElementById("left-pkg-input");
  const rightPkgInput = document.getElementById("right-pkg-input");
  const leftPkgError = document.getElementById("left-pkg-error");
  const rightPkgError = document.getElementById("right-pkg-error");
  const mapAppChoices = Array.from(document.querySelectorAll('input[name="map-app"]'));
  const customMapPackageFields = document.getElementById("custom-map-package");

  const disconnectModal = document.getElementById("disconnect-modal");
  const openDisconnectBtn = document.getElementById("open-disconnect-modal-btn");
  const cancelDisconnectBtn = document.getElementById("cancel-disconnect-btn");
  const confirmDisconnectBtn = document.getElementById("confirm-disconnect-btn");
  const autoBootToggleBtn = document.getElementById("auto-boot-toggle-btn");
  const autoWakeToggleBtn = document.getElementById("auto-wake-toggle-btn");

  const tracks = [
    { title: "Night Drive Telemetry", artist: "Blue Hour", elapsed: 134, duration: 248 },
    { title: "Seoul Expressway 88", artist: "Blue Hour", elapsed: 0, duration: 222 },
    { title: "Midnight Horizon", artist: "Blue Hour", elapsed: 0, duration: 259 }
  ];
  let trackIndex = 0;
  let isPlaying = true;
  const locationAvailable = window.isSecureContext && Boolean(navigator.geolocation);
  let fallbackCity = cityOptions.find(option => option.getAttribute("aria-selected") === "true").dataset;
  let useLocation = false;
  let weatherRequest = 0;
  let showDriving = new URLSearchParams(window.location.search).get("view") === "driving";
  let lastTriggerEl = null;
  let selectedMapApp = mapAppChoices.find(option => option.checked);
  let customMapPackage = rightPkgInput.value;
  let connectedObd = null;
  let testCoolantTemp = null;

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
    const city = fallbackCity;
    weatherStatusEl.textContent = useLocation ? "현재 위치 확인 중" : city.city + " 기온 조회 중";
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

    const latitude = position ? position.coords.latitude.toFixed(2) : city.latitude;
    const longitude = position ? position.coords.longitude.toFixed(2) : city.longitude;
    const source = position ? "현위치 기준" : city.city + " 기준";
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

  function classifyThermal(temp) {
    if (temp === null) return { key: "disconnected", label: "미연결" };
    if (temp < 60) return { key: "cold", label: "냉간" };
    if (temp >= 105) return { key: "overheat", label: "과열" };
    return { key: "normal", label: "정상" };
  }

  function updateObd() {
    const temp = testCoolantTemp ?? (connectedObd ? 88 : null);
    const state = classifyThermal(temp);
    const isTesting = testCoolantTemp !== null;
    const testLabel = isTesting ? " · 테스트 중" : "";
    coolantTempEl.textContent = temp === null ? "--°C" : temp + "°C";
    coolantReading.dataset.thermal = state.key;
    coolantReading.title = "냉각수 온도 · " + state.label + testLabel;
    coolantTest.hidden = testCoolantTemp === null;
    obdConnectionState.textContent = (connectedObd ? "연결됨" : "미연결") + testLabel;
    obdConnectedDevice.textContent = connectedObd ? connectedObd.name + " · " + connectedObd.protocol : "";
    openDisconnectBtn.hidden = !connectedObd;
    simObdBtns.forEach(function (btn) {
      btn.setAttribute("aria-pressed", String(Number(btn.dataset.temp) === testCoolantTemp));
    });
  }

  function updateClock() {
    const now = new Date();
    const hh = String(now.getHours()).padStart(2, "0");
    const mm = String(now.getMinutes()).padStart(2, "0");
    clockEl.dateTime = clockEl.textContent = hh + ":" + mm;
  }
  updateClock();
  setInterval(updateClock, 15000);
  updateObd();
  if (locationAvailable) {
    weatherRefreshBtn.textContent = "현위치 기온 조회";
  } else {
    weatherLocationNote.textContent = "현위치 기온은 보안 연결에서 조회할 수 있습니다.";
  }
  refreshWeather();
  setInterval(refreshWeather, 15 * 60 * 1000);

  function updateStage() {
    const settingsOpen = !diagnosticsPanel.hidden;
    const drivingVisible = showDriving && !settingsOpen;
    drivingSimStage.hidden = !drivingVisible;
    telemetryValues.hidden = drivingVisible && hudToggleBtn.getAttribute("aria-pressed") === "false";
    diagnosticsBtn.hidden = settingsOpen;
    pipStage.hidden = drivingVisible || settingsOpen;
    previewTools.hidden = drivingVisible || settingsOpen;
    root.dataset.view = drivingVisible ? "driving" : "cockpit";
    drivingViewBtn.textContent = showDriving ? "콕핏으로 돌아가기" : "주행 미리보기";
  }

  updateStage();

  drivingViewBtn.addEventListener("click", function () {
    if (!showDriving) {
      const error = splitPackageError();
      if (error) {
        splitSettingsStatus.textContent = error;
        return;
      }
    }
    showDriving = !showDriving;
    setDiagnosticsOpen(false);
    diagnosticsBtn.focus();
  });

  headlightSimBtn.addEventListener("click", function () {
    const isDark = root.getAttribute("data-theme") !== "dark";
    root.setAttribute("data-theme", isDark ? "dark" : "light");
    headlightSimBtn.setAttribute("aria-pressed", String(isDark));
    headlightSimBtn.textContent = isDark ? "미등 켜짐 (야간)" : "미등 꺼짐 (주간)";
  });

  hudToggleBtn.addEventListener("click", function () {
    const pressed = hudToggleBtn.getAttribute("aria-pressed") === "true";
    const next = !pressed;
    hudToggleBtn.setAttribute("aria-pressed", String(next));
    updateStage();
    hudToggleBtn.textContent = next ? "켜짐" : "꺼짐";
  });

  function setDiagnosticsOpen(open) {
    diagnosticsPanel.hidden = !open;
    diagnosticsBtn.setAttribute("aria-expanded", String(open));
    if (!open) {
      advancedSettings.open = false;
      voicePreview.open = false;
      obdSettings.open = false;
      closeCityListbox(false);
    }
    updateStage();
  }

  diagnosticsBtn.addEventListener("click", function () {
    setDiagnosticsOpen(true);
    closeDiagnosticsBtn.focus();
  });
  closeDiagnosticsBtn.addEventListener("click", function () {
    setDiagnosticsOpen(false);
    diagnosticsBtn.focus();
  });

  const wakeWordForm = document.getElementById("wake-word-form");
  const wakeWordInput = document.getElementById("wake-word-input");
  const wakeWordResponse = document.getElementById("wake-word-response");
  const wakeToggle = document.getElementById("voice-wake-toggle");
  const wakeWord = /^(?:재미\s*나이|제미\s*나이)[\s,，>]*/;
  const volumeStep = 10;
  const naverMapPackage = "com.nhn.android.nmap";
  const googleMapPackage = "com.google.android.apps.maps";
  const initialMapDestination = simMapDestination.textContent;
  const initialMapStatus = simMapRouteStatus.textContent;
  let previewMusicVolume = 40;
  let previewHomeCoordinates = null;
  let wakeTimer = null;
  wakeWordResponse.textContent = "미리보기 음악 볼륨 " + previewMusicVolume + "%";

  function closeWakeWindow() {
    if (wakeTimer !== null) clearTimeout(wakeTimer);
    wakeTimer = null;
  }

  wakeToggle.addEventListener("click", function () {
    closeWakeWindow();
    const enabled = wakeToggle.getAttribute("aria-checked") !== "true";
    wakeToggle.setAttribute("aria-checked", String(enabled));
    wakeToggle.textContent = enabled ? "켜짐" : "꺼짐";
    wakeWordResponse.textContent = enabled ? "‘재미나이’ 호출 대기 중" : "미리보기 음악 볼륨 " + previewMusicVolume + "%";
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
    return [rightPkgInput.value.trim(), leftPkgInput.value.trim()].find(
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
    const track = command.match(/^(다음|이전)곡(?:으로)?(?:넘겨줘|틀어줘|재생해줘)?$/);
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
    const wakeEnabled = wakeToggle.getAttribute("aria-checked") === "true";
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
    } else if (wakeEnabled && (wakeTimer === null || wakeWord.test(text))) {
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
    trackTitleEl.textContent = simTrackTitle.textContent = track.title;
    trackArtistEl.textContent = simTrackArtist.textContent = track.artist;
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
    playPauseBtn.setAttribute("aria-label", action);
    playPauseBtn.setAttribute("aria-pressed", String(isPlaying));
    playPauseText.textContent = action;
    playPauseShape.setAttribute("d", isPlaying ? "M6 4h4v16H6zM14 4h4v16h-4z" : "M8 4l12 8-12 8z");
    simPlayPauseBtn.setAttribute("aria-label", action);
    simPlayPauseBtn.textContent = action;
    mediaPlayBadge.textContent = isPlaying ? "재생 중" : "일시정지";
  }

  function togglePlayback() {
    setPlayback(!isPlaying);
  }

  function skipTrack(offset) {
    trackIndex = (trackIndex + offset + tracks.length) % tracks.length;
    updateTrack();
  }

  updateTrack();
  playPauseBtn.addEventListener("click", togglePlayback);
  simPlayPauseBtn.addEventListener("click", togglePlayback);
  [prevTrackBtn, simPrevTrackBtn].forEach(function (button) {
    button.addEventListener("click", function () { skipTrack(-1); });
  });
  [nextTrackBtn, simNextTrackBtn].forEach(function (button) {
    button.addEventListener("click", function () { skipTrack(1); });
  });

  ratioToggleBtn.addEventListener("click", function () {
    const cur = pipStage.getAttribute("data-ratio");
    const next = cur === "35-65" ? "50-50" : "35-65";
    pipStage.dataset.ratio = drivingSimStage.dataset.ratio = next;
    ratioToggleBtn.setAttribute("aria-pressed", String(next === "50-50"));
    ratioToggleBtn.textContent = next === "50-50" ? "비율 50:50" : "비율 35:65";
  });

  swapPanesBtn.addEventListener("click", function () {
    const swapped = pipStage.getAttribute("data-swapped") === "true";
    const next = !swapped;
    pipStage.dataset.swapped = drivingSimStage.dataset.swapped = String(next);
    swapPanesBtn.setAttribute("aria-pressed", String(next));
    updatePaneTitles();
  });

  function updatePaneTitles() {
    const swapped = pipStage.dataset.swapped === "true";
    leftPaneTitle.textContent = (swapped ? "우측" : "좌측") + " PIP · YouTube Music";
    rightPaneTitle.textContent = (swapped ? "좌측" : "우측") + " PIP · " + selectedMapApp.dataset.appName;
  }

  launchDualBtn.addEventListener("click", function () {
    const error = splitPackageError();
    if (error) {
      launchStatusText.textContent = error;
      return;
    }
    launchDualBtn.setAttribute("aria-busy", "true");
    launchDualBtn.disabled = true;
    launchStatusText.textContent = "분할 화면을 준비하는 중입니다.";
    setTimeout(function () {
      launchDualBtn.removeAttribute("aria-busy");
      launchDualBtn.disabled = false;
      const validationError = splitPackageError();
      if (validationError) {
        launchStatusText.textContent = validationError;
        return;
      }
      launchStatusText.textContent = "분할 화면 준비 완료";
      showDriving = true;
      updateStage();
      diagnosticsBtn.focus();
    }, 350);
  });

  launchNavBtn.addEventListener("click", function () {
    const packageName = rightPkgInput.value.trim();
    launchStatusText.textContent = isPackageName(packageName)
      ? selectedMapApp.dataset.appName + "(" + packageName + ") 단독 실행 미리보기"
      : "설정에서 지도 앱 패키지명을 확인해 주세요.";
  });

  simObdBtns.forEach(function (btn) {
    btn.addEventListener("click", function () {
      const temp = Number(btn.dataset.temp);
      testCoolantTemp = temp === testCoolantTemp ? null : temp;
      updateObd();
    });
  });

  obdScanBtn.addEventListener("click", function () {
    if (obdScanBtn.getAttribute("aria-busy") === "true") return;
    obdScanBtn.setAttribute("aria-busy", "true");
    obdDeviceList.hidden = true;
    obdScanStatus.textContent = "예시 기기를 검색 중입니다.";
    setTimeout(function () {
      obdScanBtn.removeAttribute("aria-busy");
      obdDeviceList.hidden = false;
      obdScanStatus.textContent = "연결할 기기를 선택하세요.";
    }, 400);
  });

  obdConnectBtns.forEach(function (button) {
    button.addEventListener("click", function () {
      connectedObd = { name: button.dataset.name, protocol: button.dataset.protocol };
      testCoolantTemp = null;
      obdDeviceList.hidden = true;
      obdScanStatus.textContent = "";
      updateObd();
      obdScanBtn.focus();
    });
  });

  const splitSettingsStatus = document.getElementById("split-settings-status");

  function isPackageName(value) {
    return /^[a-zA-Z][\w]*(?:\.[a-zA-Z][\w]*)+$/.test(value.trim());
  }

  function splitPackageError() {
    if (!isPackageName(leftPkgInput.value) || !isPackageName(rightPkgInput.value)) {
      return "설정에서 음악 앱과 지도 앱의 패키지명을 확인해 주세요.";
    }
    return leftPkgInput.value.trim() === rightPkgInput.value.trim() ? "서로 다른 분할 앱을 선택해 주세요." : "";
  }

  function validatePackageInput(input, errorEl) {
    const invalid = !isPackageName(input.value);
    input.setAttribute("aria-invalid", String(invalid));
    errorEl.hidden = !invalid;
    splitSettingsStatus.textContent = "";
  }
  leftPkgInput.addEventListener("input", function () {
    validatePackageInput(leftPkgInput, leftPkgError);
  });
  rightPkgInput.addEventListener("input", function () {
    customMapPackage = rightPkgInput.value;
    validatePackageInput(rightPkgInput, rightPkgError);
  });

  function updateMapApp() {
    const isCustom = selectedMapApp.value === "custom";
    customMapPackageFields.hidden = !isCustom;
    rightPkgInput.value = isCustom ? customMapPackage : selectedMapApp.value;
    validatePackageInput(rightPkgInput, rightPkgError);

    const name = selectedMapApp.dataset.appName;
    simMapAppName.textContent = name;
    launchNavBtn.textContent = name + " 단독 실행";
    updatePaneTitles();
  }

  mapAppChoices.forEach(function (choice) {
    choice.addEventListener("change", function () {
      if (!choice.checked) return;
      selectedMapApp = choice;
      updateMapApp();
      simMapDestination.textContent = initialMapDestination;
      simMapRouteStatus.textContent = initialMapStatus;
      launchStatusText.textContent = "듀얼 PIP 실행으로 주행 화면을 열 수 있습니다.";
    });
  });
  updateMapApp();

  // Custom accessible listbox (replaces native select)
  function closeCityListbox(focusTrigger) {
    cityListbox.hidden = true;
    cityTrigger.setAttribute("aria-expanded", "false");
    if (focusTrigger) cityTrigger.focus();
  }

  cityTrigger.addEventListener("click", function () {
    const open = cityListbox.hidden;
    cityListbox.hidden = !open;
    cityTrigger.setAttribute("aria-expanded", String(open));
    if (open) {
      const selected = cityOptions.find(function (o) {
        return o.getAttribute("aria-selected") === "true";
      }) || cityOptions[0];
      selected.focus();
    }
  });

  cityOptions.forEach(function (opt, idx) {
    opt.addEventListener("click", function () {
      cityOptions.forEach(function (o) {
        o.setAttribute("aria-selected", "false");
      });
      opt.setAttribute("aria-selected", "true");
      fallbackCity = opt.dataset;
      cityTrigger.textContent = "대체 도시 " + fallbackCity.city;
      refreshWeather();
      closeCityListbox(true);
    });

    opt.addEventListener("keydown", function (e) {
      if (e.key === "ArrowDown" || e.key === "ArrowRight") {
        e.preventDefault();
        cityOptions[(idx + 1) % cityOptions.length].focus();
      } else if (e.key === "ArrowUp" || e.key === "ArrowLeft") {
        e.preventDefault();
        cityOptions[(idx - 1 + cityOptions.length) % cityOptions.length].focus();
      } else if (e.key === "Home") {
        e.preventDefault();
        cityOptions[0].focus();
      } else if (e.key === "End") {
        e.preventDefault();
        cityOptions[cityOptions.length - 1].focus();
      } else if (e.key === "Escape") {
        e.preventDefault();
        closeCityListbox(true);
      }
    });
  });

  // Accessible destructive confirmation modal with focus trap
  function openDisconnectModal() {
    lastTriggerEl = document.activeElement;
    disconnectModal.hidden = false;
    cancelDisconnectBtn.focus();
  }

  function closeDisconnectModal() {
    disconnectModal.hidden = true;
    (lastTriggerEl?.hidden ? obdScanBtn : lastTriggerEl)?.focus();
  }

  openDisconnectBtn.addEventListener("click", openDisconnectModal);
  if (autoBootToggleBtn) {
    autoBootToggleBtn.addEventListener("click", function () {
      const next = autoBootToggleBtn.getAttribute("aria-pressed") !== "true";
      autoBootToggleBtn.setAttribute("aria-pressed", String(next));
      autoBootToggleBtn.textContent = "부팅 시 " + (next ? "켜짐" : "꺼짐");
    });
  }
  if (autoWakeToggleBtn) {
    autoWakeToggleBtn.addEventListener("click", function () {
      const next = autoWakeToggleBtn.getAttribute("aria-pressed") !== "true";
      autoWakeToggleBtn.setAttribute("aria-pressed", String(next));
      autoWakeToggleBtn.textContent = "슬립 복귀 시 " + (next ? "켜짐" : "꺼짐");
    });
  }
  cancelDisconnectBtn.addEventListener("click", closeDisconnectModal);
  confirmDisconnectBtn.addEventListener("click", function () {
    connectedObd = null;
    testCoolantTemp = null;
    updateObd();
    closeDisconnectModal();
  });

  disconnectModal.addEventListener("keydown", function (e) {
    if (e.key === "Escape") {
      e.preventDefault();
      closeDisconnectModal();
      return;
    }
    if (e.key === "Tab") {
      const focusables = [cancelDisconnectBtn, confirmDisconnectBtn];
      const idx = focusables.indexOf(document.activeElement);
      if (e.shiftKey) {
        if (idx <= 0) {
          e.preventDefault();
          focusables[focusables.length - 1].focus();
        }
      } else {
        if (idx === focusables.length - 1) {
          e.preventDefault();
          focusables[0].focus();
        }
      }
    }
  });
})();
