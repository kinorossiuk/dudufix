package com.dudufix.cockpit.domain.ota

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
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
    private const val HTTP_OK = 200
    private const val MAX_REDIRECTS = 5
    private const val CONNECT_TIMEOUT_MILLIS = 8000
    private const val READ_TIMEOUT_MILLIS = 15000
    private const val MAX_MANIFEST_BYTES = 64 * 1024
    private const val DOWNLOAD_BUFFER_BYTES = 64 * 1024
    private const val OTA_SUBDIR = "ota"
    private const val OTA_APK_PREFIX = "dudufix-update"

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

    fun isDirectApkUrl(url: String): Boolean {
        val path = runCatching { URI(url.trim()).path }.getOrNull().orEmpty()
        return path.lowercase().endsWith(".apk")
    }

    fun resolveApkUrl(manifestUrl: String, apkField: String): String {
        val trimmed = apkField.trim()
        if (trimmed.isEmpty()) return ""
        val parsed = runCatching { URI(trimmed) }.getOrNull()
        if (parsed != null && !parsed.scheme.isNullOrBlank()) return trimmed
        return runCatching { URI(manifestUrl.trim()).resolve(trimmed).toString() }.getOrDefault(trimmed)
    }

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

        val apkSizeBytes = extractJsonLong(jsonText, "apkSizeBytes")?.coerceAtLeast(0L) ?: 0L
        val sha256 = extractJsonString(jsonText, "sha256").orEmpty().trim().lowercase()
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

    fun installedVersionInfo(context: Context): Pair<Long, String> {
        return runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            PackageInfoCompat.getLongVersionCode(info) to (info.versionName ?: "")
        }.getOrDefault(0L to "")
    }

    suspend fun fetchReleaseInfo(otaUrl: String, currentVersionCode: Long): OtaReleaseInfo {
        val validUrl = validateOtaUrl(otaUrl)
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
            val conn = openHttpGet(validUrl)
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
                parseManifestJson(bytes.toString(Charsets.UTF_8), validUrl)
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
    internal data class CachedOtaApk(val file: File, val serverUrl: String?)

    internal fun cachedApk(context: Context, serverUrl: String): CachedOtaApk? {
        val dir = File(context.cacheDir, OTA_SUBDIR)
        val apk = otaApkFile(dir, serverUrl)
        return if (apk.isFile) CachedOtaApk(apk, serverUrl) else null
    }

    /**
     * A single file operation (rename into the server-specific name) commits
     * both the APK and its source. There is no sidecar that can fall out of
     * sync.
     */
    private fun otaApkFile(otaDir: File, serverUrl: String): File =
        File(otaDir, "$OTA_APK_PREFIX-${otaServerHash(serverUrl)}.apk")

    /**
     * The partial download gets a unique, server-specific name. A canceled
     * download must never delete or hand its bytes to a download started for
     * another server (or the same one) right afterwards.
     */
    private fun otaPartFile(otaDir: File, serverUrl: String): File =
        File(otaDir, "$OTA_APK_PREFIX-${otaServerHash(serverUrl)}-${System.nanoTime()}.apk.part")

    private fun otaServerHash(serverUrl: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(serverUrl.toByteArray(StandardCharsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(16)

    suspend fun downloadApk(
        context: Context,
        release: OtaReleaseInfo,
        serverUrl: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val validUrl = validateOtaUrl(release.apkUrl)
            ?: throw IllegalArgumentException("유효하지 않은 APK 다운로드 주소입니다.")
        val otaDir = File(context.cacheDir, OTA_SUBDIR).apply { mkdirs() }
        // Drop partial files from earlier interrupted/canceled downloads so
        // unique per-download names cannot accumulate in the cache.
        otaDir.listFiles { file ->
            file.isFile &&
                file.name.startsWith("$OTA_APK_PREFIX-") &&
                file.name.endsWith(".apk.part")
        }?.forEach { stalePart -> stalePart.delete() }
        val partFile = otaPartFile(otaDir, serverUrl)
        val targetFile = otaApkFile(otaDir, serverUrl)

        val conn = openHttpGet(validUrl)
        try {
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
                partFile.delete()
                throw IllegalStateException("올바른 APK 파일이 아닙니다. 다운로드 주소를 확인하세요.")
            }

            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (release.sha256.isNotBlank() && !actualSha.equals(release.sha256, ignoreCase = true)) {
                partFile.delete()
                throw IllegalStateException("APK 무결성 검증(SHA-256)에 실패했습니다.")
            }

            if (targetFile.exists()) targetFile.delete()
            if (!partFile.renameTo(targetFile)) {
                partFile.copyTo(targetFile, overwrite = true)
                partFile.delete()
            }
            targetFile
        } catch (t: Throwable) {
            if (partFile.exists()) partFile.delete()
            throw t
        } finally {
            conn.disconnect()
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
                context.startActivity(permIntent)
                OtaInstallOutcome.NEEDS_UNKNOWN_SOURCES_PERMISSION
            }.getOrDefault(OtaInstallOutcome.ERROR)
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(installIntent)
            OtaInstallOutcome.LAUNCHED_INSTALLER
        }.getOrDefault(OtaInstallOutcome.ERROR)
    }

    private fun openHttpGet(url: String): HttpURLConnection {
        var currentUrl = url
        repeat(MAX_REDIRECTS + 1) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MILLIS
                readTimeout = READ_TIMEOUT_MILLIS
                setRequestProperty("User-Agent", "DudufixCockpit-OTA")
                setRequestProperty("Accept", "application/octet-stream, application/json, */*")
            }
            conn.connect()
            val code = conn.responseCode
            if (!isRedirectStatus(code)) {
                return conn
            }
            val location = conn.getHeaderField("Location")?.trim()
            conn.disconnect()
            if (location.isNullOrEmpty()) {
                throw IllegalStateException("리다이렉트 위치가 비어 있습니다 (HTTP $code)")
            }
            val nextUrl = runCatching { URI(currentUrl).resolve(location).toString() }.getOrNull()
                ?.let(::validateOtaUrl)
                ?: throw IllegalStateException("유효하지 않은 리다이렉트 주소입니다.")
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
        return json.substring(start, i).toLongOrNull()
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

    private fun findJsonKeyValueStart(json: String, key: String): Int? {
        var i = 0
        var inString = false
        var stringStart = -1
        while (i < json.length) {
            val c = json[i]
            if (inString) {
                if (c == '\\') {
                    i += 2
                    continue
                }
                if (c == '"') {
                    val token = json.substring(stringStart + 1, i)
                    var j = i + 1
                    while (j < json.length && json[j].isWhitespace()) j++
                    if (token == key && j < json.length && json[j] == ':') {
                        return j + 1
                    }
                    inString = false
                }
            } else if (c == '"') {
                inString = true
                stringStart = i
            }
            i++
        }
        return null
    }
}
