package com.dudufix.cockpit.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dudufix.cockpit.BuildConfig
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.data.CockpitPreferences
import com.dudufix.cockpit.data.OtaReinstallMarker
import com.dudufix.cockpit.domain.ota.OtaInstallOutcome
import com.dudufix.cockpit.domain.ota.OtaReleaseInfo
import com.dudufix.cockpit.domain.ota.OtaUpdater
import com.dudufix.cockpit.ui.icons.CockpitVectors
import com.dudufix.cockpit.ui.theme.LocalDsTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicReference

private enum class OtaStatusTone {
    INFO,
    SUCCESS,
    WARNING,
    ERROR
}

/**
 * The checked release may only be reused when it came from the server that is
 * currently saved. If the driver checks server A, switches the URL to B and
 * presses install, the release must be fetched from B instead of downloading
 * A's APK while B is stored.
 */
internal fun reusableOtaRelease(
    checkedRelease: OtaReleaseInfo?,
    checkedUrl: String?,
    currentUrl: String?
): OtaReleaseInfo? = checkedRelease?.takeIf { checkedUrl != null && checkedUrl == currentUrl }

/**
 * The checked release used for the install-button guard. A direct APK URL has
 * no manifest, so its versionCode is only the placeholder installed + 1 while
 * the downloaded archive can be several versions newer. Requiring an exact
 * match there would hide the install button after the unknown-sources screen,
 * so direct downloads rely on the archive version check instead.
 */
internal fun checkedOtaReleaseForInstall(
    checkedRelease: OtaReleaseInfo?,
    checkedUrl: String?,
    currentUrl: String?
): OtaReleaseInfo? {
    if (currentUrl != null && OtaUpdater.isDirectApkUrl(currentUrl)) return null
    return reusableOtaRelease(checkedRelease, checkedUrl, currentUrl)
}

/**
 * A previously downloaded APK is only installable while the server it came
 * from is still the current one and the file is newer than both the installed
 * build and the release that was just checked. After switching A → B, the
 * cached A APK must not be opened by the "내려받은 APK 설치하기" button, and an
 * APK left over from an older release must not shadow the checked one.
 */
internal fun installableCachedOtaApk(
    cachedApk: File?,
    cachedUrl: String?,
    currentUrl: String?,
    cachedVersionCode: Long = Long.MAX_VALUE,
    currentVersionCode: Long = 0L,
    checkedRelease: OtaReleaseInfo? = null,
    allowSameVersion: Boolean = false
): File? = cachedApk?.takeIf {
    cachedUrl != null &&
        cachedUrl == currentUrl &&
        (cachedVersionCode > currentVersionCode ||
            (allowSameVersion && cachedVersionCode == currentVersionCode)) &&
        (checkedRelease == null || cachedVersionCode == checkedRelease.versionCode)
}

/**
 * A same-version reinstall is allowed only while the marker written at download
 * time still describes this install, this server, and the cache retention
 * window. The marker lives in preferences because the driver leaves the screen
 * for the Android unknown-sources permission and the activity may be recreated
 * (or the process restarted) before they return.
 */
internal fun isReinstallMarkerValid(
    marker: OtaReinstallMarker?,
    currentVersionCode: Long,
    currentUrl: String?,
    nowMillis: Long
): Boolean {
    if (marker == null || currentUrl == null) return false
    if (marker.versionCode != currentVersionCode) return false
    // After an in-place update the installed build no longer matches the build
    // that was installed when the APK was downloaded, so the leftover cache is
    // not offered again.
    if (marker.installedVersionCode != currentVersionCode) return false
    if (marker.serverUrl != currentUrl) return false
    val age = nowMillis - marker.downloadedAtMillis
    return age in 0..OtaUpdater.EQUAL_VERSION_CACHE_TTL_MILLIS
}

/**
 * Saving a different OTA address invalidates the status card describing the
 * previous server (for example "new version available" checked from A).
 */
internal fun shouldClearOtaServerResult(reflectedUrl: String?, newUrl: String): Boolean =
    reflectedUrl != null && reflectedUrl != newUrl

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OtaSettingsPanel(prefs: CockpitPreferences) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val tokens = LocalDsTokens.current

    val (currentCode, currentName) = remember(context) { OtaUpdater.installedVersionInfo(context) }
    var otaUrlInput by remember(prefs) { mutableStateOf(prefs.loadOtaUrl()) }
    var urlError by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var isChecking by remember { mutableStateOf(false) }
    var isDownloading by remember { mutableStateOf(false) }
    var availableRelease by remember { mutableStateOf<OtaReleaseInfo?>(null) }
    // Server that produced [availableRelease]. If the driver changes the URL
    // after a check, the old release must not be downloaded from server A
    // while server B is now saved.
    var availableReleaseUrl by remember { mutableStateOf<String?>(null) }
    // Server whose result is currently described by the status card. It is
    // set even when no update exists (or the check failed), so saving a
    // different address can clear a stale "new version available" card.
    var reflectedServerUrl by remember { mutableStateOf<String?>(null) }
    // Restore a previously downloaded APK when this settings section is
    // collapsed and reopened; the APK path itself encodes its source server.
    var cachedApkFile by remember { mutableStateOf<File?>(null) }
    var cachedApkUrl by remember { mutableStateOf<String?>(null) }
    var cachedApkVersionCode by remember { mutableLongStateOf(0L) }
    var diagnosticCachedApk by remember { mutableStateOf<OtaUpdater.CachedOtaApk?>(null) }
    // Persisted so a reinstall survives the permission screen and an activity
    // recreation while the driver is away.
    var reinstallMarker by remember { mutableStateOf(prefs.otaReinstallMarker()) }
    var statusMessage by remember {
        mutableStateOf("업데이트 확인을 누르면 서버의 새 버전을 조회합니다.")
    }
    var statusTone by remember { mutableStateOf(OtaStatusTone.INFO) }

    // Keep the "install downloaded APK" button in sync with the URL field: a
    // server whose APK is still cached shows the button again when selected.
    val currentServerUrl = OtaUpdater.validateOtaUrl(otaUrlInput)
    LaunchedEffect(currentServerUrl, isDownloading) {
        if (isDownloading) return@LaunchedEffect
        delay(150L)
        val cached = withContext(Dispatchers.IO) {
            currentServerUrl?.let { OtaUpdater.cachedApk(context, it, currentCode) }
        }
        cachedApkFile = cached?.file
        cachedApkUrl = cached?.serverUrl
        cachedApkVersionCode = cached?.versionCode ?: 0L
        if (!BuildConfig.PIP_DIAGNOSTICS) {
            diagnosticCachedApk = withContext(Dispatchers.IO) {
                OtaUpdater.cachedApk(context, OtaUpdater.DIAGNOSTIC_MANIFEST_URL, currentCode)
            }
        }
    }

    val clearStaleServerResult: (String) -> Unit = { newUrl ->
        if (shouldClearOtaServerResult(reflectedServerUrl, newUrl)) {
            availableRelease = null
            availableReleaseUrl = null
            reflectedServerUrl = newUrl
            statusTone = OtaStatusTone.INFO
            statusMessage = "OTA 서버 주소가 변경되었습니다. '업데이트 확인'을 눌러 새 서버를 조회하세요."
        }
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                activeJob?.cancel()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val saveValidUrl: () -> String? = {
        val valid = OtaUpdater.validateOtaUrl(otaUrlInput)
        if (valid == null) {
            urlError = true
            statusTone = OtaStatusTone.ERROR
            statusMessage = "http 또는 https 로 시작하는 올바른 OTA 서버 주소를 입력해 주세요."
            null
        } else {
            urlError = false
            otaUrlInput = valid
            prefs.setOtaUrl(valid)
            clearStaleServerResult(valid)
            valid
        }
    }

    val launchInstaller: (File) -> Unit = { apkFile ->
        when (OtaUpdater.requestInstallApk(context, apkFile)) {
            OtaInstallOutcome.LAUNCHED_INSTALLER -> {
                statusTone = OtaStatusTone.SUCCESS
                statusMessage = "설치 화면을 열었습니다. 안내에 따라 업데이트를 완료하세요."
            }
            OtaInstallOutcome.NEEDS_UNKNOWN_SOURCES_PERMISSION -> {
                statusTone = OtaStatusTone.WARNING
                statusMessage = "출처를 알 수 없는 앱 설치를 허용한 뒤, 돌아와 내려받은 APK의 설치 버튼을 누르세요."
            }
            OtaInstallOutcome.ERROR -> {
                statusTone = OtaStatusTone.ERROR
                statusMessage = "패키지 설치기를 열 수 없습니다. 다시 시도해 주세요."
            }
        }
    }

    val startCheckOnly: () -> Unit = {
        val url = saveValidUrl()
        if (url != null && activeJob == null) {
            reflectedServerUrl = url
            isChecking = true
            statusTone = OtaStatusTone.INFO
            statusMessage = "업데이트 정보를 확인하는 중입니다..."
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val release = OtaUpdater.fetchReleaseInfo(url, currentCode)
                    availableRelease = release
                    availableReleaseUrl = url
                    if (release.versionCode > currentCode) {
                        statusTone = OtaStatusTone.SUCCESS
                        val sizeText = formatMegabytes(release.apkSizeBytes)
                        val notePart = if (release.notes.isNotBlank()) " - ${release.notes}" else ""
                        statusMessage = "새 버전 ${release.versionName} (빌드 ${release.versionCode}$sizeText) 사용 가능$notePart"
                    } else {
                        statusTone = OtaStatusTone.INFO
                        statusMessage = "현재 최신 버전(${currentName.ifBlank { currentCode.toString() }})을 사용 중입니다."
                    }
                } catch (cancelled: CancellationException) {
                    statusTone = OtaStatusTone.INFO
                    statusMessage = "업데이트 확인을 취소했습니다."
                    throw cancelled
                } catch (err: Exception) {
                    statusTone = OtaStatusTone.ERROR
                    statusMessage = "업데이트 확인 실패: ${err.message ?: "서버에 연결할 수 없습니다."}"
                } finally {
                    isChecking = false
                    activeJob = null
                }
            }
            activeJob = job
            job.start()
        }
    }

    val startDownloadAndInstall: (OtaReleaseInfo?, Boolean) -> Unit = { knownRelease, diagnostic ->
        val url = if (diagnostic) OtaUpdater.DIAGNOSTIC_MANIFEST_URL else saveValidUrl()
        if (url != null && activeJob == null) {
            if (!diagnostic) reflectedServerUrl = url
            isDownloading = true
            statusTone = OtaStatusTone.INFO
            statusMessage = if (diagnostic) "PIP 진단 버전을 확인하는 중입니다..." else "업데이트 파일을 준비하는 중입니다..."
            val job = scope.launch(start = CoroutineStart.LAZY) {
                val progressJobRef = AtomicReference<Job?>(null)
                try {
                    val release = reusableOtaRelease(knownRelease, availableReleaseUrl, url)
                        ?: OtaUpdater.fetchReleaseInfo(url, currentCode)
                    if (!diagnostic) {
                        availableRelease = release
                        availableReleaseUrl = url
                    }
                    val downloadedApk = OtaUpdater.downloadApk(context, release, url) { downloaded, total ->
                        val mbDown = formatBytesAsMb(downloaded)
                        val progressMsg = if (total > 0L) {
                            val pct = ((downloaded * 100L) / total).coerceIn(0L, 100L)
                            val mbTotal = formatBytesAsMb(total)
                            "다운로드 중... $pct% ($mbDown / $mbTotal MB)"
                        } else {
                            "다운로드 중... $mbDown MB"
                        }
                        val nextJob = launch {
                            if (isActive && isDownloading) statusMessage = progressMsg
                        }
                        progressJobRef.getAndSet(nextJob)?.cancel()
                    }
                    progressJobRef.getAndSet(null)?.cancel()
                    val marker = OtaReinstallMarker(
                        versionCode = downloadedApk.versionCode,
                        installedVersionCode = currentCode,
                        serverUrl = downloadedApk.serverUrl,
                        downloadedAtMillis = System.currentTimeMillis()
                    )
                    prefs.setOtaReinstallMarker(marker)
                    reinstallMarker = marker
                    launchInstaller(downloadedApk.file)
                } catch (cancelled: CancellationException) {
                    progressJobRef.getAndSet(null)?.cancel()
                    statusTone = OtaStatusTone.WARNING
                    statusMessage = "OTA 다운로드를 취소했습니다."
                    throw cancelled
                } catch (err: Exception) {
                    progressJobRef.getAndSet(null)?.cancel()
                    statusTone = OtaStatusTone.ERROR
                    statusMessage = "OTA 업데이트 실패: ${err.message ?: "알 수 없는 오류"}"
                } finally {
                    isDownloading = false
                    activeJob = null
                    // The official diagnostic cache is separate from the saved OTA server.
                    val cached = withContext(NonCancellable + Dispatchers.IO) {
                        OtaUpdater.cachedApk(context, url, currentCode)
                    }
                    if (diagnostic) {
                        diagnosticCachedApk = cached
                    } else {
                        cachedApkFile = cached?.file
                        cachedApkUrl = cached?.serverUrl
                        cachedApkVersionCode = cached?.versionCode ?: 0L
                    }
                }
            }
            activeJob = job
            job.start()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(tokens.surfaceRaised, RoundedCornerShape(tokens.radiusCard))
            .border(tokens.borderThin, tokens.borderDefault, RoundedCornerShape(tokens.radiusCard))
            .padding(tokens.space3),
        verticalArrangement = Arrangement.spacedBy(tokens.space3)
    ) {
        Text(
            text = "앱 업데이트",
            style = MaterialTheme.typography.titleLarge,
            color = tokens.textPrimary
        )
        Text(
            text = "설치 버전 ${currentName.ifBlank { "-" }} (빌드 $currentCode)",
            style = MaterialTheme.typography.bodyMedium,
            color = tokens.textSecondary
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(tokens.space2),
            verticalArrangement = Arrangement.spacedBy(tokens.space2)
        ) {
            OutlinedButton(
                onClick = startCheckOnly,
                enabled = !isChecking && !isDownloading,
                modifier = Modifier.heightIn(min = tokens.controlMd),
                border = BorderStroke(tokens.borderThin, tokens.borderStrong)
            ) {
                if (isChecking) {
                    CircularProgressIndicator(
                        color = tokens.textPrimary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(tokens.iconSm)
                    )
                    Spacer(modifier = Modifier.width(tokens.space2))
                    Text("확인 중...", color = tokens.textPrimary)
                } else {
                    SettingsActionIcon(CockpitVectors.Refresh)
                    Text("업데이트 확인", color = tokens.textPrimary)
                }
            }

            // Only reuse the checked release for the server that produced it.
            // After switching the URL the button must not show the previous
            // server's version name (the download itself already re-fetches).
            val release = reusableOtaRelease(
                availableRelease,
                availableReleaseUrl,
                OtaUpdater.validateOtaUrl(otaUrlInput)
            )
            val installButtonLabel = when {
                isDownloading -> "다운로드 중..."
                BuildConfig.PIP_DIAGNOSTICS && currentServerUrl == CockpitConfig.DEFAULT_OTA_URL -> "일반 버전 설치"
                release == null -> "업데이트 설치"
                release.versionCode > currentCode -> "다운로드 및 설치 (${release.versionName})"
                else -> "최신 버전 다시 설치"
            }

            Button(
                onClick = { startDownloadAndInstall(release, false) },
                enabled = !isChecking && !isDownloading,
                modifier = Modifier.heightIn(min = tokens.controlMd),
                colors = ButtonDefaults.buttonColors(
                    containerColor = tokens.actionPrimary,
                    contentColor = tokens.textOnAction,
                    disabledContainerColor = tokens.surfaceDisabled,
                    disabledContentColor = tokens.textDisabled
                )
            ) {
                if (isDownloading) {
                    CircularProgressIndicator(
                        color = tokens.textOnAction,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(tokens.iconSm)
                    )
                    Spacer(modifier = Modifier.width(tokens.space2))
                }
                Text(installButtonLabel)
            }

            if (!BuildConfig.PIP_DIAGNOSTICS) {
                val diagnosticUrl = OtaUpdater.DIAGNOSTIC_MANIFEST_URL
                val cachedDiagnostic = diagnosticCachedApk
                val readyDiagnostic = installableCachedOtaApk(
                    cachedApk = cachedDiagnostic?.file,
                    cachedUrl = cachedDiagnostic?.serverUrl,
                    currentUrl = diagnosticUrl,
                    cachedVersionCode = cachedDiagnostic?.versionCode ?: 0L,
                    currentVersionCode = currentCode,
                    allowSameVersion = isReinstallMarkerValid(
                        reinstallMarker, currentCode, diagnosticUrl, System.currentTimeMillis()
                    )
                )
                OutlinedButton(
                    onClick = {
                        if (readyDiagnostic != null) launchInstaller(readyDiagnostic)
                        else startDownloadAndInstall(null, true)
                    },
                    enabled = !isChecking && !isDownloading,
                    modifier = Modifier.heightIn(min = tokens.controlMd)
                ) {
                    Text(if (readyDiagnostic == null) "진단 버전 설치" else "내려받은 진단 APK 설치")
                }
            }

            if (isDownloading) {
                OutlinedButton(
                    onClick = { activeJob?.cancel() },
                    modifier = Modifier.heightIn(min = tokens.controlMd),
                    border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                ) {
                    Text("다운로드 취소", color = tokens.textPrimary)
                }
            }

            val readyApk = installableCachedOtaApk(
                cachedApk = cachedApkFile,
                cachedUrl = cachedApkUrl,
                currentUrl = OtaUpdater.validateOtaUrl(otaUrlInput),
                cachedVersionCode = cachedApkVersionCode,
                currentVersionCode = currentCode,
                checkedRelease = checkedOtaReleaseForInstall(
                    availableRelease,
                    availableReleaseUrl,
                    OtaUpdater.validateOtaUrl(otaUrlInput)
                ),
                allowSameVersion = isReinstallMarkerValid(
                    marker = reinstallMarker,
                    currentVersionCode = currentCode,
                    currentUrl = OtaUpdater.validateOtaUrl(otaUrlInput),
                    nowMillis = System.currentTimeMillis()
                )
            )
            if (readyApk != null && !isDownloading) {
                Button(
                    onClick = { launchInstaller(readyApk) },
                    modifier = Modifier.heightIn(min = tokens.controlMd),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.actionPrimary,
                        contentColor = tokens.textOnAction
                    )
                ) {
                    Text("내려받은 APK 설치하기")
                }
            }
        }

        val (cardBg, cardBorder, cardIconTint, cardTextColor) = when (statusTone) {
            OtaStatusTone.INFO -> listOf(tokens.infoBg, tokens.infoBorder, tokens.infoIcon, tokens.infoText)
            OtaStatusTone.SUCCESS -> listOf(tokens.successBg, tokens.successBorder, tokens.successIcon, tokens.successText)
            OtaStatusTone.WARNING -> listOf(tokens.warningBg, tokens.warningBorder, tokens.warningIcon, tokens.warningText)
            OtaStatusTone.ERROR -> listOf(tokens.errorBg, tokens.errorBorder, tokens.errorIcon, tokens.errorText)
        }
        val statusIcon = if (statusTone == OtaStatusTone.WARNING || statusTone == OtaStatusTone.ERROR) {
            CockpitVectors.AlertTriangle
        } else {
            CockpitVectors.Refresh
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(cardBg, RoundedCornerShape(tokens.radiusCard))
                .border(tokens.borderThin, cardBorder, RoundedCornerShape(tokens.radiusCard))
                .padding(tokens.space3)
                .semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(tokens.space2),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = statusIcon,
                contentDescription = null,
                tint = cardIconTint,
                modifier = Modifier.size(tokens.iconMd)
            )
            Text(
                text = statusMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = cardTextColor
            )
        }
        SettingsDisclosure("OTA 서버 설정") {
            OutlinedTextField(
                value = otaUrlInput,
                onValueChange = {
                    otaUrlInput = it
                    urlError = false
                },
                label = { Text("OTA 서버 주소 (version.json 또는 APK URL)") },
                isError = urlError,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(tokens.space2),
                verticalArrangement = Arrangement.spacedBy(tokens.space2)
            ) {
                OutlinedButton(
                    onClick = { saveValidUrl() },
                    enabled = !isChecking && !isDownloading,
                    modifier = Modifier.heightIn(min = tokens.controlMd),
                    border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                ) {
                    Text("주소 저장", color = tokens.textPrimary)
                }

                OutlinedButton(
                    onClick = {
                        otaUrlInput = CockpitConfig.DEFAULT_OTA_URL
                        urlError = false
                        prefs.setOtaUrl(CockpitConfig.DEFAULT_OTA_URL)
                        clearStaleServerResult(CockpitConfig.DEFAULT_OTA_URL)
                        statusTone = OtaStatusTone.INFO
                        statusMessage = "기본 OTA 주소로 복원했습니다."
                    },
                    enabled = !isChecking && !isDownloading,
                    modifier = Modifier.heightIn(min = tokens.controlMd),
                    border = BorderStroke(tokens.borderThin, tokens.borderStrong)
                ) {
                    Text("기본값 복원", color = tokens.textPrimary)
                }

            }
        }
    }
}

private fun formatMegabytes(bytes: Long): String {
    if (bytes <= 0L) return ""
    return ", ${formatBytesAsMb(bytes)} MB"
}

private fun formatBytesAsMb(bytes: Long): String {
    val tenths = (bytes * 10L) / (1024L * 1024L)
    return "${tenths / 10L}.${tenths % 10L}"
}
