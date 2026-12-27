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
  const weatherEl = document.getElementById("hud-weather");
  const weatherRegionEl = document.getElementById("hud-weather-city");
  const weatherIconEl = document.getElementById("hud-weather-icon");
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
        maximumAge: 0,
        timeout: 7000
      });
    });
  }

  // Same WGS84 rings as the Android HUD. No reverse-geocoding request.
  function regionAt(coords) {
    if (typeof DUDUFIX_WEATHER_REGIONS === "undefined") return null;
    const x = coords.longitude * 10000;
    const y = coords.latitude * 10000;
    for (const row of DUDUFIX_WEATHER_REGIONS.trim().split("\n")) {
      const [name, left, bottom, right, top, ring] = row.split("\t");
      if (x < left || x > right || y < bottom || y > top) continue;
      const p = ring.split(",").map(Number);
      let inside = false;
      for (let i = 0, j = p.length - 2; i < p.length; j = i, i += 2) {
        const crosses = (p[j + 1] > y) !== (p[i + 1] > y);
        if (crosses && x < p[j] + (y - p[j + 1]) * (p[i] - p[j]) / (p[i + 1] - p[j])) {
          inside = !inside;
        }
      }
      if (inside) return name;
    }
    return null;
  }

  const weatherIcons = {
    sun: "M16.5,12a4.5,4.5 0,1 1,-9,0a4.5,4.5 0,1 1,9,0 M12,1.5v2.6 M12,19.9v2.6 M1.5,12h2.6 M19.9,12h2.6 M4.6,4.6l1.8,1.8 M17.6,17.6l1.8,1.8 M4.6,19.4l1.8,-1.8 M17.6,6.4l1.8,-1.8",
    moon: "M20.8,14.3A9.2,9.2 0,1 1,9.7,3.2A8.8,8.8 0,0 0,20.8,14.3Z",
    cloud_sun: "M6.7,11.8A4,4 0,1 1,13.9,9 M10,1.5v1.7 M2,9h1.8 M4.3,3.5l1.3,1.3 M15.7,3.5l-1.3,1.3 M5.8,21a4.1,4.1 0,0 1,0.6,-8.2a6,6 0,0 1,11.4,1A3.6,3.6 0,1 1,18.4,21Z",
    cloud_moon: "M16.8,10a7.2,7.2 0,0 1,-7.3,-7.6A7.6,7.6 0,0 0,4.1,13.2 M5.8,21a4.1,4.1 0,0 1,0.6,-8.2a6,6 0,0 1,11.4,1A3.6,3.6 0,1 1,18.4,21Z",
    cloud: "M6,19a4.6,4.6 0,0 1,0.4,-9.2A6.2,6.2 0,0 1,18.5,10.5A4.3,4.3 0,0 1,18.1,19Z",
    fog: "M2,6h12m4,0h3 M5,10h17 M2,14h8m4,0h6 M4,18h14",
    rain: "M5.8,14a4,4 0,0 1,0.6,-8a6,6 0,0 1,11.3,0.8A3.6,3.6 0,1 1,18.3,14H5.8Z M8,17l-1.5,3.5 M13,17l-1.5,4.5 M18,17l-1.5,3.5",
    snow: "M12,2v20 M3.4,7l17.2,10 M3.4,17L20.6,7 M9,3.5l3,3l3,-3 M9,20.5l3,-3l3,3 M3.3,10.5l4,-1.2L6.2,5.2 M20.7,13.5l-4,1.2l1.1,4.1 M6.2,18.8l1.1,-4.1l-4,-1.2 M17.8,5.2l-1.1,4.1l4,1.2",
    storm: "M6.5,15a4.3,4.3 0,0 1,-0.2,-8.6a6,6 0,0 1,11.5,0.8A3.9,3.9 0,0 1,18,15 M13.5,10.5L9,16h6l-4.5,6",
  };

  function weatherSymbol(code, isDay) {
    if (code === 0) return [isDay ? "sun" : "moon", "맑음"];
    if (code === 1 || code === 2) return [isDay ? "cloud_sun" : "cloud_moon", "구름조금"];
    if (code === 3) return ["cloud", "흐림"];
    if (code === 45 || code === 48) return ["fog", "안개"];
    if ((code >= 51 && code <= 67) || (code >= 80 && code <= 82)) return ["rain", "비"];
    if ((code >= 71 && code <= 77) || code === 85 || code === 86) return ["snow", "눈"];
    if ([95, 96, 99].includes(code)) return ["storm", "뇌우"];
    return [null, ""];
  }

  function renderWeather(label, current) {
    const [icon, condition] = weatherSymbol(current?.weather_code, current?.is_day !== 0);
    weatherRegionEl.textContent = label;
    weatherRegionEl.hidden = !label;
    weatherIconEl.toggleAttribute("hidden", !icon);
    if (icon) weatherIconEl.querySelector("path").setAttribute("d", weatherIcons[icon]);
    weatherTempEl.textContent = current ? Math.round(current.temperature_2m) + "°C" : "--°C";
    weatherEl.title = current ? [label, condition, "외기 온도 " + weatherTempEl.textContent].filter(Boolean).join(" · ") : "외기 온도 미수신";
    weatherEl.setAttribute("aria-label", weatherEl.title);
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
    endpoint.search = new URLSearchParams({ latitude, longitude, current: "temperature_2m,weather_code,is_day" });
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 6000);
    try {
      const response = await fetch(endpoint, { signal: controller.signal });
      if (!response.ok) throw new Error("Weather request failed");
      const data = await response.json();
      const temperature = data.current?.temperature_2m;
      if (!Number.isFinite(temperature)) throw new Error("Temperature unavailable");
      if (request !== weatherRequest) return;

      const label = position ? regionAt(position.coords) || "현위치" : city;
      weatherCityEl.textContent = label;
      renderWeather(label, data.current);
      weatherStatusEl.textContent = locationError ? locationError + " · 대체 도시 사용" : (position ? source : "");
    } catch {
      if (request !== weatherRequest) return;
      renderWeather("", null);
      weatherCityEl.textContent = "미수신";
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

  const QR_ALIGN = {
    1: [], 2: [6, 18], 3: [6, 22], 4: [6, 26], 5: [6, 30], 6: [6, 34],
    7: [6, 22, 38], 8: [6, 24, 42], 9: [6, 26, 46], 10: [6, 28, 50],
    11: [6, 30, 54], 12: [6, 32, 58], 13: [6, 34, 62], 14: [6, 26, 46, 66],
    15: [6, 26, 48, 70]
  };
  const QR_EC_L = {
    1: [7, 1], 2: [10, 1], 3: [15, 1], 4: [20, 1], 5: [26, 1],
    6: [18, 2], 7: [20, 2], 8: [24, 2], 9: [30, 2], 10: [18, 4],
    11: [20, 4], 12: [24, 4], 13: [26, 4], 14: [30, 4], 15: [22, 6]
  };
  const QR_TOTAL_CW = {
    1: 26, 2: 44, 3: 70, 4: 100, 5: 134, 6: 172, 7: 196, 8: 242,
    9: 292, 10: 346, 11: 404, 12: 466, 13: 532, 14: 581, 15: 655
  };
  const GF_EXP = new Uint8Array(512);
  const GF_LOG = new Uint8Array(256);
  {
    let val = 1;
    for (let i = 0; i < 255; i++) {
      GF_EXP[i] = val;
      GF_LOG[val] = i;
      val <<= 1;
      if (val & 0x100) val ^= 0x11d;
    }
    for (let i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255];
  }
  function gfMul(a, b) {
    return a === 0 || b === 0 ? 0 : GF_EXP[GF_LOG[a] + GF_LOG[b]];
  }
  function rsGeneratorPoly(ecLen) {
    let poly = [1];
    for (let i = 0; i < ecLen; i++) {
      const next = new Array(poly.length + 1).fill(0);
      const root = GF_EXP[i];
      for (let j = 0; j < poly.length; j++) {
        next[j] ^= poly[j];
        next[j + 1] ^= gfMul(poly[j], root);
      }
      poly = next;
    }
    return poly;
  }
  function rsComputeEc(block, ecLen) {
    const poly = rsGeneratorPoly(ecLen);
    const rem = new Uint8Array(ecLen);
    for (const byteVal of block) {
      const factor = byteVal ^ rem[0];
      for (let j = 0; j < ecLen - 1; j++) {
        rem[j] = rem[j + 1] ^ gfMul(poly[j + 1], factor);
      }
      rem[ecLen - 1] = gfMul(poly[ecLen], factor);
    }
    return Array.from(rem);
  }
  function qrMaskPredicate(mask, y, x) {
    switch (mask) {
      case 0: return (y + x) % 2 === 0;
      case 1: return y % 2 === 0;
      case 2: return x % 3 === 0;
      case 3: return (y + x) % 3 === 0;
      case 4: return (Math.floor(y / 2) + Math.floor(x / 3)) % 2 === 0;
      case 5: return ((y * x) % 2) + ((y * x) % 3) === 0;
      case 6: return (((y * x) % 2) + ((y * x) % 3)) % 2 === 0;
      default: return (((y + x) % 2) + ((y * x) % 3)) % 2 === 0;
    }
  }
  function writeQrFormatBits(grid, mask) {
    const n = grid.length;
    const data5 = (0b01 << 3) | mask;
    let rem = data5 << 10;
    for (let b = 14; b >= 10; b--) {
      if (rem & (1 << b)) rem ^= 0x537 << (b - 10);
    }
    const formatBits = ((data5 << 10) | rem) ^ 0x5412;
    const bit = pos => ((formatBits >>> pos) & 1) === 1;
    const topLeftCoords = [
      [8, 0], [8, 1], [8, 2], [8, 3], [8, 4], [8, 5], [8, 7], [8, 8],
      [7, 8], [5, 8], [4, 8], [3, 8], [2, 8], [1, 8], [0, 8]
    ];
    for (let i = 0; i < 15; i++) {
      const [x, y] = topLeftCoords[i];
      grid[y][x] = bit(i);
    }
    for (let i = 0; i < 8; i++) grid[8][n - 1 - i] = bit(i);
    for (let i = 8; i < 15; i++) grid[n - 15 + i][8] = bit(i);
  }
  function qrPenaltyScore(grid) {
    const n = grid.length;
    let penalty = 0;
    let darkCount = 0;
    function scoreLine(getCell) {
      let runColor = getCell(0);
      let runLen = 1;
      for (let i = 1; i < n; i++) {
        const c = getCell(i);
        if (c === runColor) {
          runLen++;
        } else {
          if (runLen >= 5) penalty += 3 + (runLen - 5);
          runColor = c;
          runLen = 1;
        }
      }
      if (runLen >= 5) penalty += 3 + (runLen - 5);
      for (let i = 0; i <= n - 11; i++) {
        let p1 = true;
        let p2 = true;
        const pat1 = [1, 0, 1, 1, 1, 0, 1, 0, 0, 0, 0];
        const pat2 = [0, 0, 0, 0, 1, 0, 1, 1, 1, 0, 1];
        for (let k = 0; k < 11; k++) {
          const v = getCell(i + k) ? 1 : 0;
          if (v !== pat1[k]) p1 = false;
          if (v !== pat2[k]) p2 = false;
        }
        if (p1) penalty += 40;
        if (p2) penalty += 40;
      }
    }
    for (let y = 0; y < n; y++) {
      scoreLine(x => grid[y][x]);
      for (let x = 0; x < n; x++) {
        if (grid[y][x]) darkCount++;
        if (y + 1 < n && x + 1 < n) {
          const c = grid[y][x];
          if (grid[y][x + 1] === c && grid[y + 1][x] === c && grid[y + 1][x + 1] === c) {
            penalty += 3;
          }
        }
      }
    }
    for (let x = 0; x < n; x++) scoreLine(y => grid[y][x]);
    const percent = (darkCount * 100) / (n * n);
    penalty += Math.floor(Math.abs(percent - 50) / 5) * 10;
    return penalty;
  }
  function encodeQrCodeMatrix(text) {
    const bytes = Array.from(new TextEncoder().encode(text));
    const needsUtf8Eci = bytes.some(b => b >= 0x80);
    let version = 0;
    let dataCw = 0;
    let ecPerBlock = 0;
    let numBlocks = 0;
    for (let v = 1; v <= 15; v++) {
      const [ec, blocks] = QR_EC_L[v];
      const dcw = QR_TOTAL_CW[v] - ec * blocks;
      const countBits = v <= 9 ? 8 : 16;
      const neededBits = (needsUtf8Eci ? 12 : 0) + 4 + countBits + bytes.length * 8;
      if (neededBits <= dcw * 8) {
        version = v;
        dataCw = dcw;
        ecPerBlock = ec;
        numBlocks = blocks;
        break;
      }
    }
    if (version === 0) throw new Error("QR payload exceeds version 15 capacity");
    const bits = [];
    function pushBits(value, len) {
      for (let i = len - 1; i >= 0; i--) bits.push((value >>> i) & 1);
    }
    if (needsUtf8Eci) {
      pushBits(0b0111, 4);
      pushBits(26, 8);
    }
    pushBits(0b0100, 4);
    pushBits(bytes.length, version <= 9 ? 8 : 16);
    for (const b of bytes) pushBits(b, 8);
    const maxBits = dataCw * 8;
    const term = Math.min(4, maxBits - bits.length);
    for (let i = 0; i < term; i++) bits.push(0);
    while (bits.length % 8 !== 0) bits.push(0);
    const dataBytes = [];
    for (let i = 0; i < bits.length; i += 8) {
      let byteVal = 0;
      for (let j = 0; j < 8; j++) byteVal = (byteVal << 1) | bits[i + j];
      dataBytes.push(byteVal);
    }
    let padIdx = 0;
    while (dataBytes.length < dataCw) {
      dataBytes.push(padIdx++ % 2 === 0 ? 0xec : 0x11);
    }
    const g2Count = dataCw % numBlocks;
    const g1Count = numBlocks - g2Count;
    const shortLen = Math.floor(dataCw / numBlocks);
    const dataBlocks = [];
    const ecBlocks = [];
    let offset = 0;
    for (let b = 0; b < numBlocks; b++) {
      const len = b < g1Count ? shortLen : shortLen + 1;
      const blk = dataBytes.slice(offset, offset + len);
      offset += len;
      dataBlocks.push(blk);
      ecBlocks.push(rsComputeEc(blk, ecPerBlock));
    }
    const codewords = [];
    const maxDataLen = shortLen + (g2Count > 0 ? 1 : 0);
    for (let i = 0; i < maxDataLen; i++) {
      for (const blk of dataBlocks) if (i < blk.length) codewords.push(blk[i]);
    }
    for (let i = 0; i < ecPerBlock; i++) {
      for (const ec of ecBlocks) codewords.push(ec[i]);
    }
    const n = 17 + 4 * version;
    const modules = Array.from({ length: n }, () => new Array(n).fill(false));
    const isFunc = Array.from({ length: n }, () => new Array(n).fill(false));
    function setFunc(x, y, dark) {
      isFunc[y][x] = true;
      modules[y][x] = dark;
    }
    for (const [ox, oy] of [[0, 0], [n - 7, 0], [0, n - 7]]) {
      for (let dy = -1; dy <= 7; dy++) {
        for (let dx = -1; dx <= 7; dx++) {
          const x = ox + dx;
          const y = oy + dy;
          if (x < 0 || x >= n || y < 0 || y >= n) continue;
          const inBox = dx >= 0 && dx <= 6 && dy >= 0 && dy <= 6;
          const dark = inBox && (
            dx === 0 || dx === 6 || dy === 0 || dy === 6 ||
            (dx >= 2 && dx <= 4 && dy >= 2 && dy <= 4)
          );
          setFunc(x, y, dark);
        }
      }
    }
    for (let i = 8; i < n - 8; i++) {
      setFunc(i, 6, i % 2 === 0);
      setFunc(6, i, i % 2 === 0);
    }
    const centers = QR_ALIGN[version];
    for (const cy of centers) {
      for (const cx of centers) {
        if ((cx === 6 && cy === 6) || (cx === 6 && cy === n - 7) || (cx === n - 7 && cy === 6)) continue;
        for (let dy = -2; dy <= 2; dy++) {
          for (let dx = -2; dx <= 2; dx++) {
            setFunc(cx + dx, cy + dy, Math.max(Math.abs(dx), Math.abs(dy)) !== 1);
          }
        }
      }
    }
    for (let i = 0; i <= 8; i++) {
      if (i !== 6) {
        setFunc(i, 8, false);
        setFunc(8, i, false);
      }
    }
    for (let i = 0; i < 8; i++) {
      setFunc(n - 1 - i, 8, false);
      setFunc(8, n - 1 - i, false);
    }
    setFunc(8, n - 8, true);
    if (version >= 7) {
      let rem = version << 12;
      for (let b = 17; b >= 12; b--) {
        if (rem & (1 << b)) rem ^= 0x1f25 << (b - 12);
      }
      const verBits = (version << 12) | rem;
      for (let i = 0; i < 18; i++) {
        const dark = ((verBits >>> i) & 1) === 1;
        const a = Math.floor(i / 3);
        const b = i % 3;
        setFunc(a, n - 11 + b, dark);
        setFunc(n - 11 + b, a, dark);
      }
    }
    let bitIdx = 0;
    const totalBits = codewords.length * 8;
    let upward = true;
    for (let right = n - 1; right >= 1; right -= 2) {
      if (right === 6) right = 5;
      for (let step = 0; step < n; step++) {
        const y = upward ? n - 1 - step : step;
        for (let j = 0; j < 2; j++) {
          const x = right - j;
          if (!isFunc[y][x]) {
            const dark = bitIdx < totalBits
              ? (((codewords[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1) === 1)
              : false;
            modules[y][x] = dark;
            bitIdx++;
          }
        }
      }
      upward = !upward;
    }
    let bestGrid = null;
    let bestPenalty = Infinity;
    for (let mask = 0; mask < 8; mask++) {
      const candidate = modules.map((row, y) =>
        row.map((val, x) => (!isFunc[y][x] && qrMaskPredicate(mask, y, x) ? !val : val))
      );
      writeQrFormatBits(candidate, mask);
      const score = qrPenaltyScore(candidate);
      if (score < bestPenalty) {
        bestPenalty = score;
        bestGrid = candidate;
      }
    }
    return bestGrid;
  }

  const ADB_QR_PRESETS = {
    accessibility: {
      label: "접근성 자동복구",
      desc: "절전·재부팅 후 접근성이 꺼질 때 Dudufix가 자동으로 복구하도록 WRITE_SECURE_SETTINGS 권한을 부여합니다.",
      adb: "adb shell pm grant com.dudufix.cockpit android.permission.WRITE_SECURE_SETTINGS",
      shell: "pm grant com.dudufix.cockpit android.permission.WRITE_SECURE_SETTINGS"
    },
    full: {
      label: "FYT 초기 설정 일괄",
      desc: "접근성 자동복구, 다른 앱 위에 표시, 배터리 예외, 자유창 PIP 활성화를 한 번에 적용합니다. 자유창을 처음 켠 경우 실행 후 헤드유닛을 재부팅하세요.",
      adb: "adb shell \"pm grant com.dudufix.cockpit android.permission.WRITE_SECURE_SETTINGS && appops set com.dudufix.cockpit SYSTEM_ALERT_WINDOW allow && dumpsys deviceidle whitelist +com.dudufix.cockpit && settings put global enable_freeform_support 1 && settings put global force_resizable_activities 1\"",
      shell: "pm grant com.dudufix.cockpit android.permission.WRITE_SECURE_SETTINGS && appops set com.dudufix.cockpit SYSTEM_ALERT_WINDOW allow && dumpsys deviceidle whitelist +com.dudufix.cockpit && settings put global enable_freeform_support 1 && settings put global force_resizable_activities 1"
    },
    github: {
      label: "GitHub 토큰 등록",
      desc: "스캔한 명령의 <여기에_GitHub_토큰_입력> 자리에 스마트폰의 Fine-Grained PAT를 붙여넣고 실행하면 헤드유닛에 바로 저장됩니다.",
      adb: "adb shell am broadcast -n com.dudufix.cockpit/.receiver.AdbConfigReceiver -a com.dudufix.cockpit.ACTION_SET_GITHUB_TOKEN --es token \"<여기에_GitHub_토큰_입력>\"",
      shell: "am broadcast -n com.dudufix.cockpit/.receiver.AdbConfigReceiver -a com.dudufix.cockpit.ACTION_SET_GITHUB_TOKEN --es token \"<여기에_GitHub_토큰_입력>\""
    }
  };

  const adbQrDialog = document.getElementById("adb-qr-dialog");
  const adbQrTriggerBtn = document.getElementById("adb-qr-preview");
  const adbQrSvg = document.getElementById("adb-qr-svg");
  const adbQrDesc = document.getElementById("adb-qr-preset-desc");
  const adbQrCommandText = document.getElementById("adb-qr-command-text");
  const adbQrStatus = document.getElementById("adb-qr-status");
  const adbQrCopyBtn = document.getElementById("adb-qr-copy-btn");
  const adbQrCloseBtn = document.getElementById("adb-qr-close-btn");
  const qrPresetButtons = Array.from(document.querySelectorAll("[data-qr-preset]"));
  const qrFormatButtons = Array.from(document.querySelectorAll("[data-qr-format]"));
  let currentQrPreset = "accessibility";
  let currentQrFormat = "adb";

  function renderAdbQrDialog() {
    const preset = ADB_QR_PRESETS[currentQrPreset] || ADB_QR_PRESETS.accessibility;
    const cmd = currentQrFormat === "shell" ? preset.shell : preset.adb;
    qrPresetButtons.forEach(btn => {
      btn.setAttribute("aria-pressed", String(btn.dataset.qrPreset === currentQrPreset));
    });
    qrFormatButtons.forEach(btn => {
      btn.setAttribute("aria-pressed", String(btn.dataset.qrFormat === currentQrFormat));
    });
    adbQrDesc.textContent = preset.desc;
    adbQrCommandText.textContent = cmd;
    adbQrSvg.setAttribute("aria-label", `${preset.label} ADB 명령 QR 코드`);
    const grid = encodeQrCodeMatrix(cmd);
    const quiet = 4;
    const total = grid.length + quiet * 2;
    let pathData = "";
    for (let y = 0; y < grid.length; y++) {
      for (let x = 0; x < grid.length; x++) {
        if (grid[y][x]) pathData += `M${x + quiet} ${y + quiet}h1v1h-1z`;
      }
    }
    adbQrSvg.setAttribute("viewBox", `0 0 ${total} ${total}`);
    adbQrSvg.innerHTML = `<rect width="${total}" height="${total}" fill="var(--qr-bg)" /><path fill="var(--qr-fg)" d="${pathData}" />`;
  }

  qrPresetButtons.forEach(btn => {
    btn.addEventListener("click", () => {
      currentQrPreset = btn.dataset.qrPreset;
      adbQrStatus.textContent = "";
      renderAdbQrDialog();
    });
  });
  qrFormatButtons.forEach(btn => {
    btn.addEventListener("click", () => {
      currentQrFormat = btn.dataset.qrFormat;
      adbQrStatus.textContent = "";
      renderAdbQrDialog();
    });
  });
  adbQrTriggerBtn?.addEventListener("click", () => {
    adbQrStatus.textContent = "";
    renderAdbQrDialog();
    adbQrDialog?.showModal();
  });
  adbQrCloseBtn?.addEventListener("click", () => {
    adbQrDialog?.close();
  });
  adbQrDialog?.addEventListener("close", () => {
    adbQrTriggerBtn?.focus();
  });
  adbQrCopyBtn?.addEventListener("click", async () => {
    const cmd = adbQrCommandText.textContent;
    try {
      await navigator.clipboard.writeText(cmd);
      adbQrStatus.textContent = "현재 표시된 ADB 명령을 복사했습니다.";
      permissionStatus.textContent = "ADB 명령을 복사했습니다.";
    } catch {
      adbQrStatus.textContent = cmd;
    }
  });

  const wakeWordForm = document.getElementById("wake-word-form");
  const wakeWordInput = document.getElementById("wake-word-input");
  const wakeWordResponse = document.getElementById("wake-word-response");
  const wakeToggle = document.getElementById("voice-wake-toggle");
  const voiceTestBtn = document.getElementById("voice-test-btn");
  const wakeWord = /^(?:픽\s*[스쓰]\s*야)[\s,，>.!?。！？]*/;
  const volumeStep = 10;
  const naverMapPackage = "com.nhn.android.nmap";
  const googleMapPackage = "com.google.android.apps.maps";
  const initialMapDestination = simMapDestination.textContent;
  const initialMapStatus = simMapRouteStatus.textContent;
  let previewMusicVolume = 40;
  let previewHomeCoordinates = null;
  let wakeTimer = null;
  let resumePreview = false;
  const voiceUsage = [];
  const frequentCommands = document.getElementById("frequent-commands");

  function rememberVoiceAction(label) {
    if (!wakeToggle.checked) return;
    voiceUsage.unshift(label);
    if (voiceUsage.length > 50) voiceUsage.pop();
    const counts = new Map();
    for (const action of voiceUsage) counts.set(action, (counts.get(action) || 0) + 1);
    const items = Array.from(counts).filter(([, n]) => n >= 2)
      .sort((a, b) => b[1] - a[1]).slice(0, 3)
      .map(([name, n]) => name + " " + n + "회");
    frequentCommands.textContent = items.length ? "자주 쓰는 명령어　" + items.join(" · ") : "";
  }

  function closeWakeWindow() {
    if (wakeTimer !== null) clearTimeout(wakeTimer);
    wakeTimer = null;
    if (resumePreview) setPlayback(true);
    resumePreview = false;
    wakeWordResponse.classList.remove("listening");
    wakeWordInput.placeholder = wakeToggle.checked ? "픽스야" : "미디어 볼륨";
  }

  wakeToggle.addEventListener("change", function () {
    closeWakeWindow();
    voiceTestBtn.hidden = wakeToggle.checked;
    wakeWordForm.hidden = !wakeToggle.checked;
    wakeWordResponse.textContent = wakeToggle.checked ? "픽스야 대기 중" : "";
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
      rememberVoiceAction("볼륨 설정");
      previewMusicVolume = value;
      return "음악 볼륨을 " + previewMusicVolume + "%로 설정했습니다.";
    }

    let step = 0;
    if (/^(?:올려|높여|키워)(?:줘|주세요)?$/.test(request)) step = volumeStep;
    else if (/^(?:내려|낮춰|줄여)(?:줘|주세요)?$/.test(request)) step = -volumeStep;

    if (step === 0) {
      if (request) return null;
      rememberVoiceAction("미디어 볼륨");
      return "현재 음악 볼륨은 " + previewMusicVolume + "%입니다.";
    }
    rememberVoiceAction(step > 0 ? "볼륨 올려" : "볼륨 내려");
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
    rememberVoiceAction("집으로 길 찾기");
    return mapName + "에서 집으로 가는 길안내를 미리 보여드릴게요.";
  }

  function handleMusicCommand(command) {
    if (/^(?:(?:음악|노래)(?:을|를)?)?(?:재생|틀어|계속재생)(?:해줘|해주세요|줘|주세요)?$/.test(command)) {
      rememberVoiceAction("음악 재생");
      setPlayback(true);
      return "음악을 재생합니다.";
    }
    if (/^(?:(?:음악|노래)(?:을|를)?)?(?:일시정지|정지|멈춰)(?:해줘|해주세요|줘|주세요)?$/.test(command)) {
      rememberVoiceAction("일시정지");
      setPlayback(false);
      return "음악을 일시정지했습니다.";
    }
    const track = command.match(/^(다음|이전)곡(?:으로)?(?:(?:넘겨|틀어|재생)(?:해줘|해주세요|줘|주세요)?)?$/);
    if (!track) return null;
    rememberVoiceAction(track[1] + " 곡");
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
    if (isWake && wakeTimer !== null) {
      closeWakeWindow();
      response = "호출어 다음에는 명령만 말해 주세요.";
    } else if (isWake) {
      if (wakeEnabled) {
        resumePreview = isPlaying;
        if (resumePreview) setPlayback(false);
        wakeWordResponse.classList.add("listening");
        wakeWordInput.placeholder = "미디어 볼륨";
        wakeTimer = setTimeout(function () {
          closeWakeWindow();
          wakeWordResponse.textContent = "명령을 듣지 못했어요. 다시 불러 주세요.";
        }, 8000);
      }
      response = "지금 말씀하세요";
    } else if (wakeEnabled && wakeTimer === null) {
      response = "먼저 ‘픽스야’를 부르고 안내음을 기다려 주세요.";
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
  const otaSwap = document.getElementById("ota-swap-btn");
  let voiceEdition = false;
  otaSwap.addEventListener("click", function () {
    voiceEdition = !voiceEdition;
    document.getElementById("ota-edition").textContent = voiceEdition
      ? "Voice 1.1.4-fyt7862s-voice.5 (빌드 39)" : "Stable 1.1.4-fyt7862s (빌드 39)";
    otaSwap.textContent = voiceEdition ? "Stable로 전환" : "Voice로 전환";
    otaUrl.closest("details").hidden = voiceEdition;
    otaUrl.disabled = voiceEdition;
    otaStatus.textContent = "미리보기에서 전환했습니다. 기기에서는 Android 설치 화면에서 업데이트를 승인하세요.";
  });

  function validateOtaAddress() {
    if (voiceEdition) return true;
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
