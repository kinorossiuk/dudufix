package com.dudufix.cockpit.domain.obd

import java.util.Locale

internal sealed interface ObdDiagnosticState {
    data object Idle : ObdDiagnosticState
    data object Reading : ObdDiagnosticState
    data object Clearing : ObdDiagnosticState
    class Result(val codes: List<String>, val usesCan: Boolean, val afterClear: Boolean) : ObdDiagnosticState
    data class Message(val text: String, val isError: Boolean = true) : ObdDiagnosticState
}

internal object Elm327Diagnostics {
    private val hex = Regex("[0-9A-F]+")
    private val frame = Regex("([0-9A-F]):([0-9A-F]+)")

    suspend fun read(send: suspend (String) -> String?): ObdDiagnosticState {
        val firstDpn = send("ATDPN\r")
            ?: return ObdDiagnosticState.Message("차량 진단 통신을 확인할 수 없습니다. 시동 또는 차량 전원을 확인하고 다시 조회하세요.")
        var isCan = usesCan(firstDpn)
        var preReadCount: Int? = null
        if (isCan == null && isProtocolUnlocked(firstDpn)) {
            // Trigger ELM327 auto-protocol search with 0101 before re-reading ATDPN.
            preReadCount = send("0101\r")?.let(::reportedCodeCount)
            isCan = send("ATDPN\r")?.let(::usesCan)
        }
        if (isCan == null) {
            return ObdDiagnosticState.Message("차량 진단 통신을 확인할 수 없습니다. 시동 또는 차량 전원을 확인하고 다시 조회하세요.")
        }
        val codes = readStoredCodes(isCan, send, preReadCount)
            ?: return ObdDiagnosticState.Message("차량의 고장코드 응답을 확인할 수 없습니다. 연결 상태를 확인하고 다시 조회하세요.")
        return ObdDiagnosticState.Result(codes, isCan, afterClear = false)
    }

    suspend fun clear(isCan: Boolean, send: suspend (String) -> String?): ObdDiagnosticState {
        if (send("04\r")?.let(::confirmsClear) != true) {
            return ObdDiagnosticState.Message("소거 응답을 확인할 수 없습니다. 고장코드를 다시 조회해 확인하세요.")
        }
        val codes = readStoredCodes(isCan, send)
            ?: return ObdDiagnosticState.Message("차량이 소거에 응답했습니다. 남은 코드는 다시 조회해 확인하세요.", isError = false)
        return ObdDiagnosticState.Result(codes, isCan, afterClear = true)
    }

    private suspend fun readStoredCodes(
        isCan: Boolean,
        send: suspend (String) -> String?,
        preReadCount: Int? = null
    ): List<String>? {
        // Some non-CAN ECUs only respond to Mode 03 when they have codes to report.
        val count = preReadCount ?: send("0101\r")?.let(::reportedCodeCount)
        if (count == 0) return emptyList()
        val codes = send("03\r")?.let { parseStoredCodes(it, isCan) } ?: return null
        if (count != null && codes.size < count) return null
        return codes.distinct()
    }

    private fun reportedCodeCount(raw: String): Int? {
        val lines = responseLines(raw, "0101") ?: return null
        return lines.sumOf { line ->
            if (line.length != 12 || !line.startsWith("4101") || !hex.matches(line)) return null
            line.substring(4, 6).toInt(16) and 0x7F
        }
    }

    // AT DPN prefixes the active protocol with A when it was selected automatically.
    private fun protocolToken(raw: String): String? {
        val token = responseLines(raw, "ATDPN")?.singleOrNull() ?: return null
        return if (token.length == 2 && token.startsWith("A")) token.drop(1) else token
    }

    internal fun isProtocolUnlocked(raw: String): Boolean = protocolToken(raw) == "0"

    fun usesCan(raw: String): Boolean? = when (protocolToken(raw)) {
        "6", "7", "8", "9", "A", "B", "C" -> true
        "1", "2", "3", "4", "5" -> false
        else -> null
    }

    fun storedCodes(raw: String, usesCan: Boolean): List<String>? =
        parseStoredCodes(raw, usesCan)?.distinct()

    private fun parseStoredCodes(raw: String, usesCan: Boolean): List<String>? {
        val payloads = payloads(raw, "03", usesCan) ?: return null
        val codes = mutableListOf<String>()
        for (payload in payloads) {
            if (!payload.startsWith("43")) return null
            val data = payload.drop(2)
            val pairs = if (usesCan) {
                val count = data.take(2).toIntOrNull(16) ?: return null
                val end = 2 + count * 4
                if (data.length < end || data.drop(end).any { it != '0' }) return null
                data.substring(2, end).chunked(4).also { if ("0000" in it) return null }
            } else {
                if (data.isEmpty() || data.length % 4 != 0) return null
                data.chunked(4).filterNot { it == "0000" }
            }
            for (pair in pairs) {
                val first = pair[0].digitToInt(16)
                codes += "${"PCBU"[first ushr 2]}${first and 3}${pair.drop(1)}"
            }
        }
        return codes
    }

    fun confirmsClear(raw: String): Boolean = responseLines(raw, "04")
        ?.all { it.startsWith("44") && it.length % 2 == 0 && it.drop(2).all { byte -> byte == '0' } }
        ?: false

    private fun responseLines(raw: String, echo: String): List<String>? {
        val prompt = raw.indexOf('>')
        if (prompt < 0) return null
        return raw.substring(0, prompt).uppercase(Locale.US).lineSequence()
            .map { it.trim().removePrefix("SEARCHING...").filterNot(Char::isWhitespace) }
            .filterNot {
                it.isEmpty() ||
                    it == echo ||
                    it == "BUSINIT:...OK" ||
                    it == "BUSINIT:OK"
            }
            .toList().takeIf { it.isNotEmpty() }
    }

    private fun payloads(raw: String, echo: String, usesCan: Boolean): List<String>? {
        val lines = responseLines(raw, echo) ?: return null
        val payloads = mutableListOf<String>()
        var expectedChars = 0
        var frameIndex = 0
        val assembled = StringBuilder()
        for (line in lines) {
            if (expectedChars > 0) {
                val match = frame.matchEntire(line)
                if (match == null) {
                    if (usesCan && line.length % 2 == 0 && hex.matches(line)) {
                        payloads += line
                        continue
                    }
                    return null
                }
                if (match.groupValues[1].toInt(16) != frameIndex % 16) return null
                val bytes = match.groupValues[2]
                if (bytes.length % 2 != 0) return null
                assembled.append(bytes)
                frameIndex++
                if (assembled.length >= expectedChars) {
                    payloads += assembled.substring(0, expectedChars)
                    expectedChars = 0
                }
            } else if (usesCan && line.length == 3 && hex.matches(line)) {
                // Header-off CAN formatting uses a byte count followed by 0:, 1:, ... lines.
                expectedChars = line.toInt(16) * 2
                if (expectedChars == 0) return null
                frameIndex = 0
                assembled.clear()
            } else {
                if (line.length % 2 != 0 || !hex.matches(line)) return null
                payloads += line
            }
        }
        return payloads.takeIf { expectedChars == 0 && it.isNotEmpty() }
    }
}
