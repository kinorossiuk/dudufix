package com.dudufix.cockpit.ui

import java.net.URLEncoder

private const val NEW_ISSUE_URL = "https://github.com/kinorossiuk/dudufix/issues/new"
private const val MAX_ISSUE_URL_LENGTH = 3_500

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

private fun encodeIssueQuery(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name())
