package com.dudufix.cockpit.service

import com.dudufix.cockpit.domain.voice.VoiceCommand
import com.dudufix.cockpit.domain.voice.CommandStatus
import com.dudufix.cockpit.domain.voice.VoiceCommandOutcome
import com.dudufix.cockpit.domain.voice.VoiceDiagnostics.Event

internal enum class WakePhase(val label: String) {
    OFF("${VoiceCommand.WAKE_WORD} 꺼짐"),
    STARTING("${VoiceCommand.WAKE_WORD} 준비 중"),
    STANDBY("${VoiceCommand.WAKE_WORD} 대기 중"),
    VERIFYING("호출어 확인 중"),
    DETECTED("${VoiceCommand.WAKE_WORD} 호출 감지"),
    LISTENING("지금 말씀하세요"),
    PROCESSING("명령 확인 중"),
    RESULT("처리 완료"),
    MISSED("명령을 확인하지 못했습니다."),
    PAUSED("호출 대기 일시 정지"),
    BLOCKED("마이크 사용 중"),
    RETRYING("마이크 재연결 중"),
    ERROR("마이크 설정 확인")
}

internal data class VoiceWakeStatus(
    val phase: WakePhase = WakePhase.OFF,
    val message: String = phase.label
) {
    val enabled get() = phase != WakePhase.OFF && phase != WakePhase.ERROR
    val isError get() = phase == WakePhase.ERROR
    val temporary get() = phase == WakePhase.RESULT || phase == WakePhase.MISSED

    val headline: String
        get() = if (temporary || phase == WakePhase.LISTENING) message else phase.label
}

internal fun voiceResult(outcome: VoiceCommandOutcome): VoiceWakeStatus {
    val ok = outcome.status == CommandStatus.COMPLETED || outcome.status == CommandStatus.REQUESTED
    return VoiceWakeStatus(if (ok) WakePhase.RESULT else WakePhase.MISSED, outcome.message)
}

internal fun missedCommand(reason: Event?) = VoiceWakeStatus(
    WakePhase.MISSED, when (reason) {
        Event.NO_SPEECH -> "명령을 듣지 못했어요. 다시 불러 주세요."
        Event.REPEATED_WAKE -> "호출어 다음에는 명령만 말해 주세요."
        Event.UNKNOWN_COMMAND -> "지원하는 명령을 음성 설정에서 확인하세요."
        else -> "명령을 알아듣지 못했어요. 다시 불러 주세요."
    }
)
