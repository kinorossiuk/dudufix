package com.dudufix.cockpit.domain.ota

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.dudufix.cockpit.BuildConfig
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.service.DudufixHudOverlayService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

data class OtaReleaseInfo(
    val versionCode: Long,
    val versionName: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val sha256: String,
    val notes: String
)

enum class OtaInstallOutcome {
    LAUNCHED_INSTALLER,
    NEEDS_UNKNOWN_SOURCES_PERMISSION,
    ERROR
}

/**
 * Over-the-air update manifest parser, streaming downloader with SHA-256 verification,
 * and FileProvider APK installer launcher.
 */
object OtaUpdater {
    private const val OFFICIAL_RELEASE_DOWNLOAD = "https://github.com/kinorossiuk/dudufix/releases/download/"
    private const val OFFICIAL_LATEST = "https://github.com/kinorossiuk/dudufix/releases/latest/download/"

    // Older clients expect version-voice.json to deliver the separate .voice app.
    internal const val VOICE_MANIFEST_URL = "${OFFICIAL_LATEST}version-voice-swap.json"
    internal const val LEGACY_VOICE_PACKAGE = "com.dudufix.cockpit.voice"
    private val stableVersion = Regex("""[0-9]+\.[0-9]+\.[0-9]+-fyt7862s""")
    private val voiceVersion = Regex("""[0-9]+\.[0-9]+\.[0-9]+-fyt7862s-voice\.[0-9]+""")

    private const val HTTP_OK = 200
    private const val MAX_REDIRECTS = 5
    private const val CONNECT_TIMEOUT_MILLIS = 8000
    private const val READ_TIMEOUT_MILLIS = 15000
    private const val MAX_MANIFEST_BYTES = 64 * 1024
    private const val MAX_APK_BYTES = 512L * 1024L * 1024L
    private const val DOWNLOAD_BUFFER_BYTES = 64 * 1024
    private const val OTA_SUBDIR = "ota"
    private const val OTA_APK_PREFIX = "dudufix-update"
    private const val OTA_PART_PREFIX = "$OTA_APK_PREFIX-part-"
    private val SHA256_HEX_REGEX = Regex("^[0-9a-f]{64}$")
    private val downloadLock = Mutex()
    private val cacheLock = Any()

    /**
     * How long an APK matching the installed version stays cached. A reinstall
     * goes through the Android unknown-sources screen, so the file must survive
     * that round trip before it is cleaned up.
     */
    internal const val EQUAL_VERSION_CACHE_TTL_MILLIS = 60 * 60 * 1000L

    /**
     * Older than the installed build is a leftover from an in-place update.
     * Same version is kept for a short reinstall window, then removed so a
     * finished update does not keep offering itself.
     */
    internal fun shouldDiscardCachedApk(
        archiveVersionCode: Long,
        installedVersionCode: Long,
        ageMillis: Long
    ): Boolean = when {
        archiveVersionCode < installedVersionCode -> true
        archiveVersionCode > installedVersionCode -> false
        else -> ageMillis > EQUAL_VERSION_CACHE_TTL_MILLIS
    }

    internal fun isRedirectStatus(code: Int): Boolean =
        code in setOf(301, 302, 303, 307, 308)

    fun validateOtaUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        val parsed = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = parsed.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (parsed.host.isNullOrBlank()) return null
        return trimmed
    }

    // Old installations may have saved an obsolete official feed explicitly.
    internal fun stableSource(url: String): String = when (url) {
        "${OFFICIAL_LATEST}version-voice.json",
        "${OFFICIAL_LATEST}version-pip-diagnostics.json",
        "${OFFICIAL_LATEST}dudufix-fyt7862s-pip-diagnostics.apk" -> CockpitConfig.DEFAULT_OTA_URL
        else -> url
    }

    internal fun officialSource(voice: Boolean): String =
        if (voice) VOICE_MANIFEST_URL else CockpitConfig.DEFAULT_OTA_URL

    // A switch uses the official destination without overwriting the user's Stable URL.
    internal fun updateSource(voice: Boolean, stableUrl: String): String? =
        if (voice) VOICE_MANIFEST_URL
        else validateOtaUrl(stableUrl)?.let(::stableSource)?.takeUnless { it == VOICE_MANIFEST_URL }

    fun isDirectApkUrl(url: String): Boolean {
        val path = runCatching { URI(url.trim()).path }.getOrNull().orEmpty()
        return path.lowercase().endsWith(".apk")
    }

    // GitHub's latest redirect briefly returned the previous tag after a release.
    // Use a fresh URL for that redirect without changing custom manifest URLs.
    internal fun manifestRequestUrl(url: String, checkedAtMillis: Long): String =
        if (url == CockpitConfig.DEFAULT_OTA_URL || url == VOICE_MANIFEST_URL) {
            "$url?ota_check=$checkedAtMillis"
        } else {
            url
        }

    internal fun validateOfficialRelease(release: OtaReleaseInfo, serverUrl: String) {
        val voice = when (serverUrl) {
            VOICE_MANIFEST_URL -> true
            CockpitConfig.DEFAULT_OTA_URL -> false
            else -> return
        }
        val version = if (voice) voiceVersion else stableVersion
        val tagVersion = release.versionName.substringBefore("-voice.")
        val apk = if (voice) "dudufix-fyt7862s-voice.apk" else "dudufix-fyt7862s.apk"
        require(
            version.matches(release.versionName) &&
                release.apkUrl == "${OFFICIAL_RELEASE_DOWNLOAD}v$tagVersion/$apk" &&
                release.apkSizeBytes > 0L &&
                SHA256_HEX_REGEX.matches(release.sha256)
        ) { "공식 업데이트 정보를 확인할 수 없습니다." }
    }

    internal fun acceptsArchive(caller: String, serverUrl: String, apkPackage: String, version: String): Boolean {
        if (apkPackage != caller || caller != BuildConfig.APPLICATION_ID) return false
        return when (serverUrl) {
            VOICE_MANIFEST_URL -> voiceVersion.matches(version)
            CockpitConfig.DEFAULT_OTA_URL -> stableVersion.matches(version)
            else -> true
        }
    }

    internal fun checkInstallVersion(versionCode: Long, installedCode: Long) {
        check(versionCode >= installedCode) {
            "설치된 버전보다 낮은 APK는 업데이트할 수 없습니다 ($versionCode < $installedCode)."
        }
    }

    fun resolveApkUrl(manifestUrl: String, apkField: String): String {
        val trimmed = apkField.trim()
        if (trimmed.isEmpty()) return ""
        val parsed = runCatching { URI(trimmed) }.getOrNull()
        if (parsed != null && !parsed.scheme.isNullOrBlank()) return trimmed
        return runCatching { URI(manifestUrl.trim()).resolve(trimmed).toString() }.getOrDefault(trimmed)
    }

    /**
     * Resolves an HTTP redirect target and rejects any downgrade from https to
     * plain http. Following a redirect from a secure manifest URL must never
     * silently serve the APK over cleartext transport.
     */
    internal fun resolveSafeRedirectUrl(currentUrl: String, location: String): String? {
        val resolved = runCatching {
            URI(currentUrl).resolve(location.trim()).toString()
        }.getOrNull() ?: return null
        val safe = validateOtaUrl(resolved) ?: return null
        val currentIsHttps = runCatching { URI(currentUrl).scheme }
            .getOrNull()
            ?.equals("https", ignoreCase = true) == true
        val targetIsHttp = runCatching { URI(safe).scheme }
            .getOrNull()
            ?.equals("http", ignoreCase = true) == true
        if (currentIsHttps && targetIsHttp) return null
        return safe
    }

    internal fun hasMatchingSigner(installedDigests: Set<String>, archiveDigests: Set<String>): Boolean =
        installedDigests.isNotEmpty() && archiveDigests.isNotEmpty() && installedDigests.any { it in archiveDigests }

    fun hasZipApkMagic(firstFourBytes: ByteArray, readCount: Int): Boolean {
        return readCount >= 4 &&
            firstFourBytes[0] == 0x50.toByte() &&
            firstFourBytes[1] == 0x4B.toByte() &&
            firstFourBytes[2] == 0x03.toByte() &&
            firstFourBytes[3] == 0x04.toByte()
    }

    internal fun shouldEmitProgress(
        lastEmitNanos: Long,
        nowNanos: Long,
        downloadedBytes: Long,
        totalBytes: Long
    ): Boolean {
        if (lastEmitNanos == 0L) return true
        if (totalBytes > 0L && downloadedBytes >= totalBytes) return true
        return nowNanos - lastEmitNanos >= 120_000_000L
    }

    fun parseManifestJson(jsonText: String, manifestUrl: String): OtaReleaseInfo {
        val versionCode = extractJsonLong(jsonText, "versionCode")
            ?: throw IllegalArgumentException("OTA 버전 정보(versionCode)를 읽을 수 없습니다.")
        if (versionCode <= 0L) {
            throw IllegalArgumentException("유효하지 않은 versionCode 입니다.")
        }
        val versionName = extractJsonString(jsonText, "versionName").orEmpty().trim()
        if (versionName.isEmpty()) {
            throw IllegalArgumentException("OTA 버전 이름(versionName)이 비어 있습니다.")
        }
        val rawApkField = extractJsonString(jsonText, "apkUrl")?.takeIf { it.isNotBlank() }
            ?: extractJsonString(jsonText, "apkFile")?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("OTA APK 경로(apkUrl/apkFile)가 비어 있습니다.")
        val resolvedApkUrl = resolveApkUrl(manifestUrl, rawApkField)
        val validatedApkUrl = validateOtaUrl(resolvedApkUrl)
            ?: throw IllegalArgumentException("유효하지 않은 APK 다운로드 주소입니다.")
        val manifestIsHttps = runCatching { URI(manifestUrl.trim()).scheme }
            .getOrNull()
            ?.equals("https", ignoreCase = true) == true
        val apkIsHttp = runCatching { URI(validatedApkUrl).scheme }
            .getOrNull()
            ?.equals("http", ignoreCase = true) == true
        if (manifestIsHttps && apkIsHttp) {
            throw IllegalArgumentException("보안 연결(https) 매니페스트에서는 http APK 주소를 사용할 수 없습니다.")
        }

        val apkSizeBytes = extractJsonLong(jsonText, "apkSizeBytes")?.coerceAtLeast(0L) ?: 0L
        val sha256 = extractJsonString(jsonText, "sha256").orEmpty().trim().lowercase()
        if (!SHA256_HEX_REGEX.matches(sha256)) {
            throw IllegalArgumentException("유효한 OTA SHA-256 해시가 필요합니다.")
        }
        val notes = extractJsonString(jsonText, "notes").orEmpty().trim()

        return OtaReleaseInfo(
            versionCode = versionCode,
            versionName = versionName,
            apkUrl = validatedApkUrl,
            apkSizeBytes = apkSizeBytes,
            sha256 = sha256,
            notes = notes
        )
    }

    fun installedVersionInfo(context: Context, packageName: String = context.packageName): Pair<Long, String> {
        return runCatching {
            val info = context.packageManager.getPackageInfo(packageName, 0)
            PackageInfoCompat.getLongVersionCode(info) to (info.versionName ?: "")
        }.getOrDefault(0L to "")
    }

    suspend fun fetchReleaseInfo(otaUrl: String, currentVersionCode: Long): OtaReleaseInfo {
        val validUrl = validateOtaUrl(otaUrl)?.let(::stableSource)
            ?: throw IllegalArgumentException("올바른 http 또는 https 주소를 입력해 주세요.")
        if (isDirectApkUrl(validUrl)) {
            return OtaReleaseInfo(
                versionCode = currentVersionCode + 1L,
                versionName = "직접 지정 APK",
                apkUrl = validUrl,
                apkSizeBytes = 0L,
                sha256 = "",
                notes = "직접 입력한 APK 주소에서 설치 파일을 내려받습니다."
            )
        }
        return withContext(Dispatchers.IO) {
            val requestUrl = manifestRequestUrl(validUrl, System.currentTimeMillis())
            val conn = openHttpGet(requestUrl, revalidate = true)
            try {
                val code = conn.responseCode
                if (code != HTTP_OK) {
                    throw IllegalStateException("서버 응답 오류 (HTTP $code)")
                }
                val bytes = conn.inputStream.use { stream ->
                    val chunk = ByteArray(4096)
                    val out = java.io.ByteArrayOutputStream()
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = stream.read(chunk)
                        if (read == -1) break
                        if (out.size() + read > MAX_MANIFEST_BYTES) {
                            throw IllegalStateException("매니페스트 파일이 너무 큽니다.")
                        }
                        out.write(chunk, 0, read)
                    }
                    out.toByteArray()
                }
                val release = parseManifestJson(bytes.toString(Charsets.UTF_8), conn.url.toString())
                validateOfficialRelease(release, validUrl)
                release
            } finally {
                conn.disconnect()
            }
        }
    }

    /**
     * APK left in the cache by a previous download, plus the OTA server that
     * produced it. The server URL is part of the file name, so the APK and its
     * source can never be mismatched by a failed metadata write or a
     * cancellation right at completion.
     */
    internal data class CachedOtaApk(
        val file: File,
        val serverUrl: String,
        val versionCode: Long
    )

    /**
     * Returns the cached APK unless it has been superseded. The file name
     * carries only the server hash, so an APK left behind after an in-place
     * update would otherwise keep offering itself for installation.
     *
     * An APK for the installed version is kept: the driver may have downloaded
     * the latest build to reinstall it and still be in the Android
     * unknown-sources screen. It is cleaned up once that window has passed.
     */
    internal fun cachedApk(
        context: Context,
        serverUrl: String,
        currentVersionCode: Long
    ): CachedOtaApk? = synchronized(cacheLock) {
        val dir = File(context.cacheDir, OTA_SUBDIR)
        val apk = otaApkFile(dir, serverUrl)
        if (!apk.isFile) return null
        val archiveVersionCode = readArchiveVersionCode(context, apk, serverUrl)
        val ageMillis = (System.currentTimeMillis() - apk.lastModified()).coerceAtLeast(0L)
        if (archiveVersionCode == null ||
            shouldDiscardCachedApk(archiveVersionCode, currentVersionCode, ageMillis)
        ) {
            apk.delete()
            return null
        }
        CachedOtaApk(apk, serverUrl, archiveVersionCode)
    }

    private fun readArchiveVersionCode(context: Context, file: File, serverUrl: String): Long? {
        val archive = readDudufixArchive(context, file, serverUrl) ?: return null
        if (!hasMatchingSigner(installedSigningDigests(context), signingCertificateDigests(archive))) return null
        return PackageInfoCompat.getLongVersionCode(archive).takeIf { it > 0L }
    }

    private fun readDudufixArchive(context: Context, file: File, serverUrl: String): PackageInfo? {
        // Android 9/10 only collect archive certificates for GET_SIGNATURES,
        // even when GET_SIGNING_CERTIFICATES is requested to populate signingInfo.
        @Suppress("DEPRECATION")
        val flags = PackageManager.GET_SIGNATURES or PackageManager.GET_SIGNING_CERTIFICATES
        val archive = context.packageManager.getPackageArchiveInfo(file.absolutePath, flags)
            ?: return null
        return archive.takeIf {
            acceptsArchive(context.packageName, serverUrl, it.packageName, it.versionName.orEmpty())
        }
    }

    private fun signingCertificateDigests(info: PackageInfo?): Set<String> {
        val signingInfo = info?.signingInfo
        @Suppress("DEPRECATION")
        val signers = signingInfo?.apkContentsSigners?.takeIf { it.isNotEmpty() }
            ?: signingInfo?.signingCertificateHistory?.takeIf { it.isNotEmpty() }
            ?: info?.signatures?.takeIf { it.isNotEmpty() }
            ?: return emptySet()
        val sha256 = MessageDigest.getInstance("SHA-256")
        return signers.mapTo(linkedSetOf()) { sig ->
            sha256.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }
    }

    @Suppress("DEPRECATION")
    private fun installedSigningDigests(context: Context): Set<String> {
        val info = runCatching {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.GET_SIGNATURES or PackageManager.GET_SIGNING_CERTIFICATES
            )
        }.getOrNull()
        return signingCertificateDigests(info)
    }

    /**
     * A single file operation (rename into the server-specific name) commits
     * both the APK and its source. There is no sidecar that can fall out of
     * sync.
     */
    private fun otaApkFile(otaDir: File, serverUrl: String): File =
        File(otaDir, "$OTA_APK_PREFIX-${otaServerHash(serverUrl)}.apk")

    private fun otaServerHash(serverUrl: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(serverUrl.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(16)

    internal suspend fun downloadApk(
        context: Context,
        release: OtaReleaseInfo,
        serverUrl: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): CachedOtaApk = withContext(Dispatchers.IO) {
        downloadLock.withLock { downloadApkToCache(context, release, serverUrl, onProgress) }
    }

    private suspend fun downloadApkToCache(
        context: Context,
        release: OtaReleaseInfo,
        serverUrl: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): CachedOtaApk {
        validateOfficialRelease(release, serverUrl)
        val installedCode = BuildConfig.VERSION_CODE.toLong()
        if (release.sha256.isNotBlank()) checkInstallVersion(release.versionCode, installedCode)
        val validUrl = validateOtaUrl(release.apkUrl)
            ?: throw IllegalArgumentException("유효하지 않은 APK 다운로드 주소입니다.")
        val otaDir = File(context.cacheDir, OTA_SUBDIR).apply { mkdirs() }
        val targetFile = otaApkFile(otaDir, serverUrl)
        // Only one writer holds the download lock, so these partial files
        // belong to an interrupted download and can be discarded.
        otaDir.listFiles { file ->
            file.isFile && (file.name.startsWith(OTA_PART_PREFIX) ||
                (file.name.startsWith("$OTA_APK_PREFIX-") && file.name.endsWith(".apk.part")))
        }?.forEach { stalePart -> stalePart.delete() }

        // Keep the APK extension so Android can read its package metadata
        // before the download replaces the current cache.
        val partFile = File.createTempFile(OTA_PART_PREFIX, ".apk", otaDir)
        try {
            val revalidateDownload = validUrl.contains("/releases/latest/download/")
            val conn = openHttpGet(validUrl, revalidate = revalidateDownload)
            try {
                streamApk(conn, partFile, release, onProgress)
            } finally {
                conn.disconnect()
            }
            val archive = readDudufixArchive(context, partFile, serverUrl)
                ?: throw IllegalStateException("Dudufix APK의 패키지 정보를 읽을 수 없습니다.")
            val versionCode = PackageInfoCompat.getLongVersionCode(archive)
            check(versionCode > 0L) { "Dudufix APK의 패키지 정보를 읽을 수 없습니다." }
            checkInstallVersion(versionCode, installedCode)
            val installedSigners = installedSigningDigests(context)
            val archiveSigners = signingCertificateDigests(archive)
            if (!hasMatchingSigner(installedSigners, archiveSigners)) {
                throw IllegalStateException("APK 서명이 현재 설치된 앱과 일치하지 않습니다.")
            }
            if (release.sha256.isNotBlank() && versionCode != release.versionCode) {
                throw IllegalStateException("APK 버전이 매니페스트와 일치하지 않습니다 ($versionCode / ${release.versionCode}).")
            }
            if (serverUrl == CockpitConfig.DEFAULT_OTA_URL || serverUrl == VOICE_MANIFEST_URL) {
                check(archive.versionName == release.versionName) { "APK 버전 이름이 공식 업데이트 정보와 일치하지 않습니다." }
            }
            coroutineContext.ensureActive()
            synchronized(cacheLock) {
                try {
                    Files.move(
                        partFile.toPath(),
                        targetFile.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(
                        partFile.toPath(),
                        targetFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                }
                // Both editions update this app. Keep only the last pending installation.
                otaDir.listFiles { file ->
                    file.isFile &&
                        file.name.startsWith("$OTA_APK_PREFIX-") &&
                        file.name.endsWith(".apk") &&
                        file != targetFile
                }?.forEach { staleApk -> staleApk.delete() }
            }
            return CachedOtaApk(targetFile, serverUrl, versionCode)
        } finally {
            partFile.delete()
        }
    }

    private suspend fun streamApk(
        conn: HttpURLConnection,
        partFile: File,
        release: OtaReleaseInfo,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ) {
        val code = conn.responseCode
        if (code != HTTP_OK) {
            throw IllegalStateException("APK 다운로드 실패 (HTTP $code)")
        }
        val headerLength = conn.contentLengthLong
        val expectedTotal = when {
            headerLength > 0L -> headerLength
            release.apkSizeBytes > 0L -> release.apkSizeBytes
            else -> -1L
        }

        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
        val magic = ByteArray(4)
        var magicCount = 0
        var downloaded = 0L
        var lastProgressNanos = 0L

        conn.inputStream.use { input ->
            FileOutputStream(partFile).use { output ->
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read == -1) break
                    if (magicCount < 4) {
                        val toCopy = minOf(4 - magicCount, read)
                        System.arraycopy(buffer, 0, magic, magicCount, toCopy)
                        magicCount += toCopy
                    }
                    output.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    downloaded += read
                    if (downloaded > MAX_APK_BYTES) {
                        throw IllegalStateException("APK 파일이 허용 최대 크기를 초과했습니다.")
                    }
                    if (release.apkSizeBytes > 0L && downloaded > release.apkSizeBytes) {
                        throw IllegalStateException("APK 파일 크기가 매니페스트와 일치하지 않습니다 ($downloaded / ${release.apkSizeBytes} bytes).")
                    }
                    val nowNanos = System.nanoTime()
                    if (shouldEmitProgress(lastProgressNanos, nowNanos, downloaded, expectedTotal)) {
                        lastProgressNanos = nowNanos
                        onProgress(downloaded, expectedTotal)
                    }
                }
                onProgress(downloaded, expectedTotal)
                output.fd.sync()
            }
        }

        if (!hasZipApkMagic(magic, magicCount)) {
            throw IllegalStateException("올바른 APK 파일이 아닙니다. 다운로드 주소를 확인하세요.")
        }

        // A truncated transfer can still start with the ZIP magic bytes,
        // so compare the received length with both the HTTP header and the
        // manifest before the file is committed to the cache.
        if (headerLength > 0L && downloaded != headerLength) {
            throw IllegalStateException("APK 다운로드 크기가 일치하지 않습니다 ($downloaded / $headerLength bytes).")
        }
        if (release.apkSizeBytes > 0L && downloaded != release.apkSizeBytes) {
            throw IllegalStateException("APK 파일 크기가 매니페스트와 일치하지 않습니다 ($downloaded / ${release.apkSizeBytes} bytes).")
        }

        val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
        if (release.sha256.isNotBlank() && !actualSha.equals(release.sha256, ignoreCase = true)) {
            throw IllegalStateException("APK 무결성 검증(SHA-256)에 실패했습니다.")
        }
    }

    fun requestInstallApk(context: Context, apkFile: File): OtaInstallOutcome {
        if (!apkFile.exists()) return OtaInstallOutcome.ERROR
        if (!context.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching {
                DudufixHudOverlayService.blockOverlayForOtaInstall(context)
                context.startActivity(permIntent)
                OtaInstallOutcome.NEEDS_UNKNOWN_SOURCES_PERMISSION
            }.getOrElse {
                DudufixHudOverlayService.setSystemDialogObscureBlocked(false, context)
                OtaInstallOutcome.ERROR
            }
        }
        return runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            DudufixHudOverlayService.blockOverlayForOtaInstall(context)
            context.startActivity(installIntent)
            OtaInstallOutcome.LAUNCHED_INSTALLER
        }.getOrElse {
            DudufixHudOverlayService.setSystemDialogObscureBlocked(false, context)
            OtaInstallOutcome.ERROR
        }
    }

    private suspend fun openHttpGet(url: String, revalidate: Boolean = false): HttpURLConnection {
        var currentUrl = url
        repeat(MAX_REDIRECTS + 1) {
            coroutineContext.ensureActive()
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MILLIS
                readTimeout = READ_TIMEOUT_MILLIS
                setRequestProperty("User-Agent", "DudufixCockpit-OTA")
                setRequestProperty("Accept", "application/octet-stream, application/json, */*")
                if (revalidate) {
                    useCaches = false
                    setRequestProperty("Cache-Control", "no-cache")
                    setRequestProperty("Pragma", "no-cache")
                }
            }
            val code = try {
                conn.connect()
                conn.responseCode
            } catch (error: Throwable) {
                conn.disconnect()
                throw error
            }
            if (!isRedirectStatus(code)) {
                return conn
            }
            val location = conn.getHeaderField("Location")?.trim()
            conn.disconnect()
            if (location.isNullOrEmpty()) {
                throw IllegalStateException("리다이렉트 위치가 비어 있습니다 (HTTP $code)")
            }
            val nextUrl = resolveSafeRedirectUrl(currentUrl, location)
                ?: throw IllegalStateException("유효하지 않거나 보안이 약화된 리다이렉트 주소입니다.")
            currentUrl = nextUrl
        }
        throw IllegalStateException("리다이렉트 횟수가 너무 많습니다.")
    }

    private fun extractJsonLong(json: String, key: String): Long? {
        val keyIndex = findJsonKeyValueStart(json, key) ?: return null
        var i = keyIndex
        while (i < json.length && json[i].isWhitespace()) i++
        if (i >= json.length) return null
        val start = i
        if (json[i] == '-') i++
        while (i < json.length && json[i].isDigit()) i++
        if (i == start || (i == start + 1 && json[start] == '-')) return null
        val valueEnd = i
        while (i < json.length && json[i].isWhitespace()) i++
        if (i < json.length && json[i] != ',' && json[i] != '}' && json[i] != ']') return null
        return json.substring(start, valueEnd).toLongOrNull()
    }

    private fun extractJsonString(json: String, key: String): String? {
        val keyIndex = findJsonKeyValueStart(json, key) ?: return null
        var i = keyIndex
        while (i < json.length && json[i].isWhitespace()) i++
        if (i >= json.length || json[i] != '"') return null
        i++
        val sb = StringBuilder()
        while (i < json.length) {
            val c = json[i]
            if (c == '"') return sb.toString()
            if (c == '\\' && i + 1 < json.length) {
                i++
                when (val esc = json[i]) {
                    '"', '\\', '/' -> sb.append(esc)
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (i + 4 < json.length) {
                            val code = json.substring(i + 1, i + 5).toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 4
                            }
                        }
                    }
                    else -> sb.append(esc)
                }
            } else {
                sb.append(c)
            }
            i++
        }
        return null
    }

    /**
     * Finds the value start of a top-level manifest field. Depth tracking keeps
     * a nested object such as `"previous": { "versionCode": 99 }` from hiding
     * the real top-level `versionCode`.
     */
    private fun findJsonKeyValueStart(json: String, key: String): Int? {
        var i = 0
        var inString = false
        var stringStart = -1
        var braceDepth = 0
        var bracketDepth = 0
        var expectingKey = false
        while (i < json.length) {
            val c = json[i]
            if (inString) {
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (c == '"') {
                    inString = false
                    val token = json.substring(stringStart + 1, i)
                    var j = i + 1
                    while (j < json.length && json[j].isWhitespace()) j++
                    val isKey = expectingKey && j < json.length && json[j] == ':'
                    if (isKey) {
                        expectingKey = false
                        if (braceDepth == 1 && bracketDepth == 0 && token == key) {
                            return j + 1
                        }
                    }
                }
            } else {
                when (c) {
                    '"' -> {
                        inString = true
                        stringStart = i
                    }
                    '{' -> {
                        braceDepth++
                        expectingKey = braceDepth == 1
                    }
                    '[' -> {
                        bracketDepth++
                        expectingKey = false
                    }
                    '}' -> {
                        braceDepth--
                        expectingKey = false
                    }
                    ']' -> {
                        bracketDepth--
                        expectingKey = false
                    }
                    ',' -> expectingKey = braceDepth == 1 && bracketDepth == 0
                    ':' -> expectingKey = false
                }
            }
            i++
        }
        return null
    }
}
