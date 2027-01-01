package com.dudufix.cockpit.domain.voice

import com.dudufix.cockpit.domain.voice.VoiceDiagnostics.Event
import java.time.Instant
import java.time.format.DateTimeParseException

/** The guide and the usage summary share the bounded command names in the Voice journal. */
internal enum class VoiceExample(val key: String, val phrase: String) {
    VOLUME("get_volume", "지금 볼륨 몇이야"),
    LEVEL("set_volume", "볼륨 삼십"),
    UP("volume_up", "볼륨 올려"),
    DOWN("volume_down", "볼륨 내려"),
    PLAY("play", "음악 재생"),
    PAUSE("pause", "일시정지"),
    NEXT("next", "다음 곡"),
    PREVIOUS("previous", "이전 곡"),
    HOME("home", "집으로 길 찾기");

    // The journal deliberately never includes the requested volume.
    val usageLabel get() = if (this == LEVEL) "볼륨 설정" else phrase
}

internal data class VoiceUsage(val example: VoiceExample, val count: Int)

internal fun cueProblem(event: Event): String? = when (event) {
    Event.CUE_NO_FOCUS -> "오디오 포커스 거부"
    Event.CUE_BUSY -> "통화 등으로 안내음 생략"
    Event.CUE_MUTED -> "미디어 음소거"
    Event.CUE_FAILED -> "안내음 재생 실패"
    else -> null
}

internal data class RecentWake(
    val at: Instant,
    val cue: String? = null,
    val command: VoiceExample? = null,
    val result: String? = null
)

internal data class VoiceGuide(
    val recent: RecentWake? = null,
    val frequent: List<VoiceUsage> = emptyList()
) {
    val suggestion get() = frequent.firstOrNull()?.example?.phrase ?: "미디어 볼륨"
}

/** Consumes complete journal rows in acquisition order, never transcripts or manual tests. */
internal class VoiceGuideIndex {
    private val recentCommands = ArrayDeque<VoiceExample>()
    private var turnKey: Pair<String, String>? = null
    var guide = VoiceGuide()
        private set

    fun accept(line: String) {
        val fields = line.trimEnd('\r', '\n').split('\t', limit = 7)
        if (fields.size != 7 || fields[3].isBlank() || (fields[4].toLongOrNull() ?: 0) < 1) return
        val event = fields[5]
        val key = fields[3] to fields[4]
        if (event == "WAKE") {
            if (turnKey == key) return
            val at = try { Instant.parse(fields[0]) } catch (_: DateTimeParseException) { return }
            turnKey = key
            guide = guide.copy(recent = RecentWake(at))
            return
        }
        val last = guide.recent ?: return
        if (key != turnKey || last.result != null) return
        val next = when (event) {
            "CUE_STARTED" -> last.copy(cue = "기본 안내음 재생 요청")
            "CUE_PLAYED" -> last.copy(cue = "안내음 재생 완료")
            "CUE_NO_FOCUS", "CUE_BUSY", "CUE_MUTED", "CUE_FAILED" -> last.copy(cue = cueProblem(Event.valueOf(event)))
            "COMMAND" -> last.copy(command = VoiceExample.entries.find { fields[6] == "type=${it.key}" })
            "NO_SPEECH" -> last.copy(result = "명령 대기 시간 종료")
            "EMPTY_DECODE", "UNKNOWN_COMMAND" -> last.copy(result = "명령을 알아듣지 못함")
            "NO_VOLUME" -> last.copy(result = "볼륨 변경 없음")
            "CANCELLED" -> last.copy(result = "취소함")
            "REPEATED_WAKE" -> last.copy(result = "호출어 반복")
            "COMMAND_ERROR" -> last.copy(result = "처리 오류")
            "INTERRUPTED" -> last.copy(result = "중단됨")
            "RESULT" -> {
                val result = when (fields[6]) {
                    "status=completed" -> "처리 완료"
                    "status=requested" -> "앱에 요청 전달"
                    "status=precondition" -> "설정 확인 필요"
                    "status=blocked" -> "실행 차단"
                    "status=unsupported" -> "지원하지 않는 명령"
                    "status=failed" -> "실행 실패"
                    else -> return
                }
                if (last.command != null && fields[6] in listOf("status=completed", "status=requested")) {
                    recentCommands.addFirst(last.command)
                    if (recentCommands.size > WINDOW) recentCommands.removeLast()
                    // Stable sorting breaks ties by most recent use.
                    val ranked = recentCommands.groupingBy { it }.eachCount()
                        .filterValues { it >= 2 }.map { VoiceUsage(it.key, it.value) }
                        .sortedByDescending { it.count }.take(3)
                    guide = guide.copy(frequent = ranked)
                }
                last.copy(result = result)
            }
            else -> return
        }
        guide = guide.copy(recent = next)
    }

    companion object {
        const val WINDOW = 50
    }
}
