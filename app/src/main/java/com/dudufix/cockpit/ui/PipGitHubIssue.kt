package com.dudufix.cockpit.ui

import android.content.Context
import com.dudufix.cockpit.BuildConfig
import com.dudufix.cockpit.service.PipDiagnostics
import com.dudufix.cockpit.service.selectPipIssueReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

private const val NEW_ISSUE_URL = "https://github.com/kinorossiuk/dudufix/issues/new"
private const val ISSUES_API_URL = "https://api.github.com/repos/kinorossiuk/dudufix/issues"
private const val MAX_ISSUE_URL_LENGTH = 3_500
private const val MAX_API_ISSUE_BODY_LENGTH = 60_000
private const val MAX_ERROR_RESPONSE_BYTES = 64 * 1024
private const val CONNECT_TIMEOUT_MILLIS = 10_000
private const val READ_TIMEOUT_MILLIS = 15_000
private const val MIN_TOKEN_LENGTH = 20

internal data class CreatedGitHubIssue(
    val number: Int,
    val htmlUrl: String
)

internal sealed class GitHubIssueUploadResult {
    data class Success(val issue: CreatedGitHubIssue) : GitHubIssueUploadResult()
    data class Error(val message: String) : GitHubIssueUploadResult()
}

internal fun buildPipGitHubIssueUrl(report: String?, failureMessage: String?): String {
    val title = "[PIP] 배치 문제"
    val description = failureMessage?.take(180).orEmpty()
    val intro = "### 발생 증상\n\n$description\n\n### 재현 방법\n\n"

    fun issueUrl(lines: List<String>, truncated: Boolean = false): String {
        val body = buildString {
            append(intro)
            if (lines.isNotEmpty()) {
                append("\n\n### PIP 진단 로그\n\n")
                if (truncated) append("최근 시도의 일부 줄을 생략했습니다.\n\n")
                append(lines.joinToString("\n") { "    $it" })
            }
        }
        return "$NEW_ISSUE_URL?title=${encodeIssueQuery(title)}&body=${encodeIssueQuery(body)}"
    }

    val lines = report?.lines().orEmpty()
    val full = issueUrl(lines)
    if (full.length <= MAX_ISSUE_URL_LENGTH) return full

    // Retain the device header, failure/result, and launch configuration first.
    val priority = (listOf(0, lines.lastIndex, lines.lastIndex - 1) +
        (1..4) + lines.indices.reversed()).distinct().filter { it in lines.indices }
    val kept = sortedSetOf<Int>()
    var url = issueUrl(emptyList())
    for (index in priority) {
        kept.add(index)
        val candidate = issueUrl(kept.map(lines::get), truncated = true)
        if (candidate.length <= MAX_ISSUE_URL_LENGTH) {
            url = candidate
        } else {
            kept.remove(index)
        }
    }
    return url
}

internal fun normalizeGitHubToken(raw: String): String? {
    val cleaned = raw.replace("\r", "").replace("\n", "").trim()
    if (cleaned.length < MIN_TOKEN_LENGTH) return null
    if (cleaned.any { ch -> ch !in '!'..'~' }) return null
    return cleaned
}

internal fun maskGitHubToken(token: String): String {
    val trimmed = token.trim()
    if (trimmed.length <= 8) return "****"
    val prefix = when {
        trimmed.startsWith("github_pat_") -> "github_pat_"
        else -> trimmed.take(4)
    }
    return "$prefix...${trimmed.takeLast(4)}"
}

internal fun buildPipGitHubIssueTitle(
    failureMessage: String?,
    versionName: String? = null
): String {
    val ver = versionName?.trim()?.takeIf { it.isNotEmpty() }?.let { "[$it] " }.orEmpty()
    val summary = failureMessage?.trim()?.replace(Regex("\\s+"), " ")?.take(64).orEmpty()
    return if (summary.isNotEmpty()) {
        "[PIP] $ver$summary"
    } else {
        "[PIP] ${ver}진단 로그"
    }
}

internal fun buildPipGitHubIssueBody(
    deviceSnapshot: String?,
    report: String?,
    failureMessage: String?,
    maxBodyLength: Int = MAX_API_ISSUE_BODY_LENGTH,
    priorityReport: String? = null
): String {
    require(maxBodyLength >= 0)
    val headerSection = buildString {
        if (!failureMessage.isNullOrBlank()) {
            append("### 발생 증상\n\n")
            append(failureMessage.trim().take(300))
            append("\n\n")
        }
        if (!deviceSnapshot.isNullOrBlank()) {
            append("### 기기 및 권한 상태\n\n")
            append(deviceSnapshot.trim())
            append("\n\n")
        }
        append("### PIP 진단 로그\n\n")
    }
    val rawReport = report?.trim()
    if (rawReport.isNullOrEmpty()) {
        return "${headerSection}(기록된 PIP 실행 로그 없음)".take(maxBodyLength)
    }

    val full = "${headerSection}```text\n$rawReport\n```"
    if (full.length <= maxBodyLength) return full

    var fallbackReport = rawReport
    val sections = rawReport.split("\n\n")
    val isExport = sections.firstOrNull() == "Dudufix PIP diagnostics"
    if (isExport) {
        val reports = sections.drop(1)
        val launches = reports.filterNot { section ->
            section.lineSequence().drop(1).firstOrNull()?.matches(Regex("""\+\d+ms TC .*""")) == true
        }
        val remainingReports = rawReport.removePrefix("${sections.first()}\n\n")
        val selected = priorityReport?.takeIf { it.isNotEmpty() && remainingReports.contains(it) }
            ?: selectPipIssueReport(launches, failureScreen = failureMessage != null)
            ?: if (failureMessage == null && launches.isEmpty()) reports.firstOrNull() else null
        if (selected != null) {
            val notice = "... (일부 중간 줄 생략) ..."
            val prefix = "$headerSection```text\n${sections.first()}\n\n$selected"
            val suffix = "\n```"
            val selectedIndex = remainingReports.indexOf(selected)
            val otherReports = remainingReports.removeRange(selectedIndex, selectedIndex + selected.length).trim()
            val separator = "\n\n$notice\n\n"
            val available = maxBodyLength - prefix.length - suffix.length
            if (available >= separator.length) {
                return prefix + separator + otherReports.take(available - separator.length) + suffix
            }
            if (available >= 0) return prefix + suffix
            fallbackReport = "${sections.first()}\n\n$selected"
        }
    }

    val lines = fallbackReport.lines()
    val firstLine = lines.firstOrNull().orEmpty()
    val notice = "... (일부 중간 줄 생략) ..."
    val tail = mutableListOf<String>()
    val overhead = headerSection.length + "```text\n".length + firstLine.length + 1 + notice.length + 1 + "\n```".length
    var remaining = (maxBodyLength - overhead).coerceAtLeast(0)
    for (index in lines.lastIndex downTo 1) {
        val line = lines[index]
        val cost = line.length + if (tail.isEmpty()) 0 else 1
        if (cost > remaining) break
        tail.add(line)
        remaining -= cost
    }
    tail.reverse()
    val truncatedReport = buildList {
        if (firstLine.isNotEmpty()) add(firstLine)
        add(notice)
        addAll(tail)
    }.joinToString("\n")
    return "${headerSection}```text\n$truncatedReport\n```".take(maxBodyLength)
}

internal fun escapeJsonString(value: String): String = buildString(value.length + 16) {
    for (ch in value) {
        when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (ch.code < 0x20) {
                append("\\u")
                append(ch.code.toString(16).padStart(4, '0'))
            } else {
                append(ch)
            }
        }
    }
}

internal fun buildPipGitHubIssuePayloadJson(title: String, body: String): String =
    """{"title":"${escapeJsonString(title)}","body":"${escapeJsonString(body)}"}"""

internal fun parseCreatedGitHubIssueResponse(json: String): CreatedGitHubIssue? {
    val numberMatch = Regex(""""number"\s*:\s*(\d+)""").find(json) ?: return null
    val number = numberMatch.groupValues[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
    val urlCandidates = Regex(""""html_url"\s*:\s*"((?:[^"\\]|\\.)*)"""")
        .findAll(json)
        .map { it.groupValues[1].replace("\\/", "/") }
        .filter { it.isNotBlank() }
        .toList()
    val htmlUrl = urlCandidates.firstOrNull { Regex(""".*/issues/\d+$""").matches(it) }
        ?: urlCandidates.firstOrNull()
        ?: return null
    return CreatedGitHubIssue(number = number, htmlUrl = htmlUrl)
}

internal fun formatGitHubIssueUploadError(httpCode: Int, responseBody: String?): String = when (httpCode) {
    401 -> "GitHub 토큰이 유효하지 않거나 만료되었습니다. 설정에서 새 토큰을 저장해 주세요."
    403 -> "GitHub 토큰에 Issues 쓰기 권한이 없습니다. Fine-Grained PAT에서 Issues (Read and write) 권한을 허용해 주세요."
    404 -> "저장소 접근 권한이 없습니다. 토큰 대상 저장소(kinorossiuk/dudufix)를 확인해 주세요."
    422 -> "이슈 생성 요청이 거부되었습니다. 토큰 권한과 로그 내용을 확인해 주세요."
    429 -> "요청이 너무 많습니다. 잠시 후 다시 시도해 주세요."
    else -> "GitHub 전송 실패 (HTTP $httpCode). 잠시 후 다시 시도해 주세요."
}

internal suspend fun uploadPipDiagnosticIssue(
    context: Context,
    rawToken: String,
    failureMessage: String?
): GitHubIssueUploadResult {
    val token = normalizeGitHubToken(rawToken)
        ?: return GitHubIssueUploadResult.Error("GitHub 토큰이 등록되지 않았거나 형식이 올바르지 않습니다.")
    val appContext = context.applicationContext
    val snapshot = withContext(Dispatchers.Default) { PipDiagnostics.collectDeviceSnapshot(appContext) }
    val report = withContext(Dispatchers.IO) { PipDiagnostics.export(appContext) }
    val priorityReport = withContext(Dispatchers.IO) {
        PipDiagnostics.reportForIssue(appContext, failureScreen = failureMessage != null)
    }
    val title = buildPipGitHubIssueTitle(failureMessage, BuildConfig.VERSION_NAME)
    val body = buildPipGitHubIssueBody(snapshot, report, failureMessage, priorityReport = priorityReport)
    val payload = buildPipGitHubIssuePayloadJson(title, body)

    return withContext(Dispatchers.IO) {
        val connection = (URL(ISSUES_API_URL).openConnection() as? HttpURLConnection)
            ?: return@withContext GitHubIssueUploadResult.Error("GitHub 연결을 초기화하지 못했습니다.")
        try {
            connection.requestMethod = "POST"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MILLIS
            connection.readTimeout = READ_TIMEOUT_MILLIS
            connection.doOutput = true
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("User-Agent", "DudufixCockpit/${BuildConfig.VERSION_NAME}")
            connection.outputStream.use { out ->
                out.write(payload.toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val responseText = stream?.use { input ->
                val bytes = input.readBytes()
                val limited = if (bytes.size > MAX_ERROR_RESPONSE_BYTES) {
                    bytes.copyOf(MAX_ERROR_RESPONSE_BYTES)
                } else {
                    bytes
                }
                String(limited, Charsets.UTF_8)
            }.orEmpty()
            if (code in 200..299) {
                val created = parseCreatedGitHubIssueResponse(responseText)
                if (created != null) {
                    GitHubIssueUploadResult.Success(created)
                } else {
                    GitHubIssueUploadResult.Error("이슈가 생성되었으나 응답을 해석하지 못했습니다.")
                }
            } else {
                GitHubIssueUploadResult.Error(formatGitHubIssueUploadError(code, responseText))
            }
        } catch (_: IOException) {
            GitHubIssueUploadResult.Error("네트워크 오류로 전송하지 못했습니다. 차량 인터넷 연결을 확인해 주세요.")
        } finally {
            connection.disconnect()
        }
    }
}

private fun encodeIssueQuery(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())
