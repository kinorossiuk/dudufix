package com.dudufix.cockpit.domain.voice

import com.dudufix.cockpit.data.CockpitConfig
import java.text.Normalizer

internal sealed interface VoiceCommand {
    data object Wake : VoiceCommand
    data object NavigateHome : VoiceCommand
    data object UnsupportedDestination : VoiceCommand
    data object GetVolume : VoiceCommand
    data class SetVolume(val percent: Int) : VoiceCommand
    data class AdjustVolume(val up: Boolean) : VoiceCommand
    enum class Music : VoiceCommand { PLAY, PAUSE, NEXT, PREVIOUS }

    companion object {
        const val WAKE_WORD = "픽스야"
        private val wakeWord = Regex("^(?:$WAKE_WORD|픽쓰야)[,，>.!?。]*")
        private val volumePrefix = Regex("^(?:음악|미디어)?(?:볼륨|소리)[을를]?(?:좀)?")
        private val volumeSuffix = Regex("(?:퍼센트|프로|%)?(?:으?로)?(?:설정해줘|설정해주세요|설정해|맞춰줘|맞춰주세요|맞춰|해줘|해주세요|해|줘|주세요)?$")
        private val sinoNumber = Regex("^([일이삼사오육칠팔구])?십([일이삼사오육칠팔구])?$")
        private val digits = listOf("일", "이", "삼", "사", "오", "육", "칠", "팔", "구")
        private val nativeDigits = listOf("하나", "둘", "셋", "넷", "다섯", "여섯", "일곱", "여덟", "아홉")
        private val shortenedDigits = listOf("한", "두", "세", "네")
        private val nativeTens = listOf("열", "스물", "서른", "마흔", "쉰", "예순", "일흔", "여든", "아흔")
        private val musicPrefix = "(?:(?:음악|노래)[을를]?)?"
        private val requestSuffix = "(?:해줘|해주세요|줘|주세요)?"
        private val play = Regex("^$musicPrefix(?:재생|틀어|계속재생)$requestSuffix$")
        private val pause = Regex("^$musicPrefix(?:일시정지|정지|멈춰)$requestSuffix$")
        private val next = Regex("^다음곡(?:으로)?(?:(?:넘겨|틀어|재생)$requestSuffix)?$")
        private val previous = Regex("^이전곡(?:으로)?(?:(?:넘겨|틀어|재생)$requestSuffix)?$")
        private val home = Regex("^(?:우리)?집(?:으로|에|까지)(?:가는길)?(?:안내|길안내|길찾기)(?:해|해줘|해주세요|줘|주세요)?$")
        private val otherDestination = Regex("^.+(?:으로|로|에|까지)(?:안내|길안내|길찾기)$requestSuffix$")
        private val volumeUp = Regex("^(?:올려|높여|키워)(?:줘|주세요)?$")
        private val volumeDown = Regex("^(?:내려|낮춰|줄여)(?:줘|주세요)?$")

        fun isWakeWord(utterance: String): Boolean = parse(utterance) == Wake

        fun parse(utterance: String): VoiceCommand? {
            val text = Normalizer.normalize(utterance, Normalizer.Form.NFKC)
                .filterNot(Char::isWhitespace).trimEnd('.', '!', '?', '。')
            val command = text.replaceFirst(wakeWord, "")
            if (text.isNotEmpty() && command.isEmpty()) return Wake

            return when {
                play.matches(command) -> Music.PLAY
                pause.matches(command) -> Music.PAUSE
                next.matches(command) -> Music.NEXT
                previous.matches(command) -> Music.PREVIOUS
                home.matches(command) -> NavigateHome
                otherDestination.matches(command) -> UnsupportedDestination
                volumePrefix.containsMatchIn(command) -> parseVolume(command.replaceFirst(volumePrefix, ""))
                else -> null
            }
        }

        private fun parseVolume(text: String): VoiceCommand? {
            if (text.isEmpty()) return GetVolume
            if (volumeUp.matches(text)) return AdjustVolume(up = true)
            if (volumeDown.matches(text)) return AdjustVolume(up = false)
            val amount = text.replace(volumeSuffix, "")
            val percent = amount.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toIntOrNull()
                ?: koreanNumber(amount)
                ?: return null
            return percent.takeIf { it in 0..100 }?.let(::SetVolume)
        }

        private fun koreanNumber(text: String): Int? {
            if (text in listOf("영", "공", "빵")) return 0
            if (text == "백" || text == "일백") return 100
            val digit = digits.indexOf(text)
            if (digit >= 0) return digit + 1
            val nativeDigit = nativeDigits.indexOf(text)
            if (nativeDigit >= 0) return nativeDigit + 1
            val shortenedDigit = shortenedDigits.indexOf(text)
            if (shortenedDigit >= 0) return shortenedDigit + 1
            sinoNumber.matchEntire(text)?.destructured?.let { (tens, units) ->
                val ten = if (tens.isEmpty()) 1 else digits.indexOf(tens) + 1
                return ten * 10 + digits.indexOf(units) + 1
            }
            if (text == "스무") return 20
            val index = nativeTens.indexOfFirst { text.startsWith(it) }
            if (index < 0) return null
            val units = text.removePrefix(nativeTens[index])
            val unit = nativeDigits.indexOf(units).takeIf { it >= 0 } ?: shortenedDigits.indexOf(units)
            if (units.isNotEmpty() && unit < 0) return null
            return (index + 1) * 10 + unit + 1
        }
    }
}

internal data class HomeCoordinates(val latitude: Double, val longitude: Double) {
    companion object {
        private val decimal = Regex("^[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?$")

        fun parse(text: String): HomeCoordinates? {
            val parts = text.split(',').map(String::trim)
            if (parts.size != 2 || !parts.all(decimal::matches)) return null
            val latitude = parts[0].toDoubleOrNull() ?: return null
            val longitude = parts[1].toDoubleOrNull() ?: return null
            if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
            return HomeCoordinates(latitude, longitude)
        }
    }
}

internal enum class VoiceMap(val packageName: String, val label: String) {
    NAVER(CockpitConfig.DEFAULT_RIGHT_PACKAGE, "네이버지도"),
    GOOGLE("com.google.android.apps.maps", "Google 지도");

    fun supports(home: HomeCoordinates): Boolean = this != NAVER ||
        (home.latitude in 31.43..44.35 && home.longitude in 122.37..132.0)

    companion object {
        fun from(config: CockpitConfig): VoiceMap? = sequenceOf(config.rightPackage, config.leftPackage)
            .mapNotNull { packageName -> entries.firstOrNull { it.packageName == packageName } }
            .firstOrNull()
    }
}
