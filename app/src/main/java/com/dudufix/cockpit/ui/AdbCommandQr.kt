package com.dudufix.cockpit.ui

import com.dudufix.cockpit.BuildConfig
import com.dudufix.cockpit.receiver.AdbConfigReceiver
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Locale

internal data class QrBitMatrix(
    val size: Int,
    private val modules: BooleanArray
) {
    init {
        require(size > 0 && modules.size == size * size) { "Invalid QR matrix dimensions." }
    }

    fun isDark(x: Int, y: Int): Boolean = modules[y * size + x]

    override fun equals(other: Any?): Boolean =
        this === other || (other is QrBitMatrix && size == other.size && modules.contentEquals(other.modules))

    override fun hashCode(): Int = 31 * size + modules.contentHashCode()
}

internal fun encodeQrBitMatrix(content: String, quietZoneModules: Int = 4): QrBitMatrix {
    require(content.isNotBlank()) { "QR content must not be blank." }
    require(quietZoneModules >= 0) { "Quiet zone modules must be non-negative." }
    val hints = mapOf(
        EncodeHintType.CHARACTER_SET to "UTF-8",
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
        EncodeHintType.MARGIN to quietZoneModules
    )
    val bitMatrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
    val size = bitMatrix.width
    require(size > 0 && size == bitMatrix.height) { "Expected square QR matrix." }
    val modules = BooleanArray(size * size)
    for (y in 0 until size) {
        val rowOffset = y * size
        for (x in 0 until size) {
            modules[rowOffset + x] = bitMatrix.get(x, y)
        }
    }
    return QrBitMatrix(size = size, modules = modules)
}

internal enum class AdbCommandFormat(val labelKo: String) {
    ADB_SHELL("PC·터미널 (adb shell)"),
    LOCAL_SHELL("스마트폰 ADB 셸 (명령만)")
}

internal enum class AdbQrPreset(val labelKo: String, val descriptionKo: String) {
    ACCESSIBILITY_SELF_HEAL(
        labelKo = "접근성 자동복구",
        descriptionKo = "절전·재부팅 후 접근성이 꺼질 때 Dudufix가 자동으로 복구하도록 WRITE_SECURE_SETTINGS 권한을 부여합니다."
    ),
    FULL_FYT_SETUP(
        labelKo = "FYT 초기 설정 일괄",
        descriptionKo = "접근성 자동복구, 다른 앱 위에 표시, 배터리 예외, 자유창 PIP 활성화를 한 번에 적용합니다. 자유창을 처음 켠 경우 실행 후 헤드유닛을 재부팅하세요."
    ),
    GITHUB_REPORT_TOKEN(
        labelKo = "GitHub 토큰 등록",
        descriptionKo = "스캔한 명령의 <여기에_GitHub_토큰_입력> 자리에 스마트폰의 Fine-Grained PAT를 붙여넣고 실행하면 헤드유닛에 바로 저장됩니다."
    )
}

private val ANDROID_PACKAGE_NAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

internal fun buildAdbSetupCommand(
    packageName: String,
    preset: AdbQrPreset,
    format: AdbCommandFormat
): String {
    val pkg = packageName.trim().ifEmpty { BuildConfig.APPLICATION_ID }
    require(ANDROID_PACKAGE_NAME_REGEX.matches(pkg)) { "Invalid Android package name: $pkg" }
    return when (preset) {
        AdbQrPreset.ACCESSIBILITY_SELF_HEAL -> {
            val body = "pm grant $pkg android.permission.WRITE_SECURE_SETTINGS"
            when (format) {
                AdbCommandFormat.ADB_SHELL -> "adb shell $body"
                AdbCommandFormat.LOCAL_SHELL -> body
            }
        }
        AdbQrPreset.FULL_FYT_SETUP -> {
            val body = "pm grant $pkg android.permission.WRITE_SECURE_SETTINGS && " +
                "appops set $pkg SYSTEM_ALERT_WINDOW allow && " +
                "dumpsys deviceidle whitelist +$pkg && " +
                "settings put global enable_freeform_support 1 && " +
                "settings put global force_resizable_activities 1"
            when (format) {
                AdbCommandFormat.ADB_SHELL -> "adb shell \"$body\""
                AdbCommandFormat.LOCAL_SHELL -> body
            }
        }
        AdbQrPreset.GITHUB_REPORT_TOKEN -> {
            val body = "am broadcast -n ${AdbConfigReceiver.adbComponent(pkg)} " +
                "-a $pkg.ACTION_SET_GITHUB_TOKEN " +
                "--es ${AdbConfigReceiver.EXTRA_TOKEN} \"<여기에_GitHub_토큰_입력>\""
            when (format) {
                AdbCommandFormat.ADB_SHELL -> "adb shell $body"
                AdbCommandFormat.LOCAL_SHELL -> body
            }
        }
    }
}

internal data class InterfaceIpv4Candidate(
    val interfaceName: String,
    val hostAddress: String,
    val isLoopback: Boolean,
    val isSiteLocal: Boolean,
    val isLinkLocal: Boolean = false
)

private val EXCLUDED_IFACE_PREFIXES = listOf("lo", "dummy", "rmnet", "ccmni", "pdp", "tun", "ppp", "clat")
private val PREFERRED_LAN_IFACE_PREFIXES = listOf("wlan", "ap", "swlan", "eth", "en", "rndis", "usb")

internal fun selectPreferredLanIpv4(candidates: List<InterfaceIpv4Candidate>): String? {
    val usable = candidates.filter { candidate ->
        val host = candidate.hostAddress.trim()
        val iface = candidate.interfaceName.trim().lowercase(Locale.US)
        if (candidate.isLoopback || candidate.isLinkLocal) return@filter false
        if (host.isEmpty() || ':' in host) return@filter false
        if (host == "0.0.0.0" || host.startsWith("127.") || host.startsWith("169.254.")) return@filter false
        if (EXCLUDED_IFACE_PREFIXES.any { prefix -> iface == prefix || iface.startsWith(prefix) }) return@filter false
        true
    }
    if (usable.isEmpty()) return null
    val preferredSiteLocal = usable.firstOrNull { candidate ->
        val iface = candidate.interfaceName.trim().lowercase(Locale.US)
        candidate.isSiteLocal && PREFERRED_LAN_IFACE_PREFIXES.any { iface.startsWith(it) }
    }
    if (preferredSiteLocal != null) return preferredSiteLocal.hostAddress.trim()
    val anySiteLocal = usable.firstOrNull { it.isSiteLocal }
    if (anySiteLocal != null) return anySiteLocal.hostAddress.trim()
    return usable.first().hostAddress.trim()
}

internal fun detectDeviceLanIpv4(): String? = runCatching {
    val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
    val candidates = mutableListOf<InterfaceIpv4Candidate>()
    while (interfaces.hasMoreElements()) {
        val nif = interfaces.nextElement()
        if (!nif.isUp || nif.isLoopback) continue
        val addrs = nif.inetAddresses
        while (addrs.hasMoreElements()) {
            val addr = addrs.nextElement()
            if (addr is Inet4Address) {
                val host = addr.hostAddress ?: continue
                candidates.add(
                    InterfaceIpv4Candidate(
                        interfaceName = nif.name.orEmpty(),
                        hostAddress = host,
                        isLoopback = addr.isLoopbackAddress,
                        isSiteLocal = addr.isSiteLocalAddress,
                        isLinkLocal = addr.isLinkLocalAddress
                    )
                )
            }
        }
    }
    selectPreferredLanIpv4(candidates)
}.getOrNull()
