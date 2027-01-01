package com.dudufix.cockpit.domain.voice

import com.dudufix.cockpit.data.CockpitConfig
import java.text.Normalizer

internal sealed interface VoiceCommand {
    data object Wake : VoiceCommand
    data object NavigateHome : VoiceCommand
    data object UnsupportedDestination : VoiceCommand
    data object AskVolume : VoiceCommand
    data object GetVolume : VoiceCommand
    data class SetVolume(val percent: Int) : VoiceCommand
    data class AdjustVolume(val up: Boolean) : VoiceCommand
    enum class Music : VoiceCommand { PLAY, PAUSE, NEXT, PREVIOUS }

    companion object {
        const val WAKE_LABEL = "픽스 · 픽스야"
        const val VOLUME_PROMPT = "몇 퍼센트로 바꿀까요?"
        // Common substitutions can open the microphone only as a complete utterance.
        // Never remove a sound-alike from the beginning of a command.
        private val wakeWord = Regex("^(?:[픽빅피][스쓰]야?|믹스야)[,，>.!?。]*")
        private val wakePrefix = Regex("^픽[스쓰]야?[,，>.!?。]*")
        private const val TRACK = "(?:곡|노래|음악|트랙)"
        private const val MUSIC = "(?:음악|노래|뮤직|유튜브뮤직|미디어)"
        private const val PLEASE = "(?:좀|쫌|조금|쪼끔|살짝|약간|한번)?"
        private const val REQUEST = "(?:줘|죠|져|조|주세요|주라|줄래요?|주실래요?|주겠어|주실수있나요|줄수있어|줄수있나요|봐|봐줘|요)?"
        private const val DO = "(?:해)?$REQUEST"
        private const val NOW = "(?:지금|현재)?"
        private const val TRACK_ACTION = "(?:넘겨|바꿔|돌려|틀어|들어|재생해?|들려|가|돌아가|이동해?)"
        private val lead = Regex("^(?:저기|있잖아|그러면|그럼|이제)?[,，]?$NOW")
        private val play = Regex("^(?:(?:듣던|아까듣던|다시|계속)?$MUSIC(?:을|를|들)?$PLEASE)?(?:다시|계속|이어서)?(?:재생해?|틀어|재개해?)$REQUEST$")
        private val playMusic = Regex("^$MUSIC[을를]?$PLEASE(?:(?:다시|계속)?들어(?:줘|주세요)|(?:들려|켜|시작해?)$REQUEST)$")
        private val pause = Regex("^(?:(?:잠깐|잠시)?$MUSIC[을를]?$PLEASE)?(?:잠깐|잠시)?(?:일시정지해?|정지해?|멈춰|(?:재생)?중지해?)$REQUEST$")
        private val stopMusic = Regex("^$MUSIC[을를]?$PLEASE(?:잠깐|잠시)?(?:꺼|그만틀어)$REQUEST$")
        private fun track(direction: String) =
            Regex("^$direction$TRACK(?:으로|로|을|를)?[.,]?$PLEASE(?:(?:다시)?$TRACK_ACTION$REQUEST)?$")
        private val next = track("다음")
        private val previous = track("(?:이전|전|앞|방금듣던|아까듣던)")
        private val nextTrackAction = Regex("^다음(?:으로)?(?:틀어|넘겨|바꿔|재생해?)$REQUEST$")
        private val skip = Regex("^(?:(?:이|지금듣는)?$TRACK[을를]?$PLEASE)?(?:넘겨|스킵해?)$REQUEST$")
        private val home = Regex("^(?:우리)?집(?:으로|에|까지)(?:가는)?$PLEASE" +
            "(?:(?:길)?(?:안내|찾기)$DO|길을?$PLEASE(?:찾아|알려)$REQUEST|알려줘|가자|가줘|데려다줘)$")
        private val otherDestination = Regex("^.+(?:으로|로|에|까지)(?:안내|길안내|길찾기)$DO$")
        private val volumePrefix = Regex("^(?:$MUSIC)?(?:볼?볼륨|소리(?:크기)?|음?음량)[을를]?(?:[,，])?")
        private val query = Regex("^[이가은는]?$NOW(?:몇(?:퍼센트|프로|%|단계|정도)?|얼마(?:나)?|어느정도)" +
            "(?:야|이야|에요|예요|인가요|니|지|이지|인지|인지좀|로돼있어|로되어있어)?(?:알려$REQUEST)?$")
        private val readVolume = Regex("^(?:은|는)?$NOW$PLEASE(?:알려|말해|확인해|보여)$REQUEST$")
        private const val STEP = "$PLEASE(?:만)?(?:더)?"
        private val volumeUp = Regex("^$STEP(?:올려|높여|키워|크게해?|크게틀어|높게해)$REQUEST$")
        private val volumeDown = Regex("^$STEP(?:내려|낮춰|줄여|작게해?|작게틀어|낮게해|조용히해)$REQUEST$")
        private val musicLouder = Regex("^$MUSIC[을를]?$STEP(?:키워|크게해?|크게틀어|올려)$REQUEST$")
        private val musicQuieter = Regex("^$MUSIC[을를]?$STEP(?:줄여|작게해?|작게틀어|낮춰|내려)$REQUEST$")
        private val directionOnly = Regex("^$STEP(?:크게해?|작게해?|키워|줄여|낮춰|높여)$REQUEST$")
        private val volumeRequest = Regex("^$PLEASE(?:바꿔|변경해?|설정해?|조절해?|맞춰)$REQUEST$")
        // Missing particles in a longer request can hide a dropped syllable ("삼십으로" -> "35").
        // Ask for a clean number instead of applying a guess.
        private val unclearLevel = Regex("^[0-9]{1,3}(?:설정해?|맞춰|바꿔|변경해?)$REQUEST$")
        private val level = Regex("^$PLEASE([0-9]{1,3}|[가-힣]{1,6}?)(퍼센트|프로|%)?(으?로)?" +
            "(?:설정해?|맞춰|바꿔|변경해?|해)?$REQUEST$")
        private val levelDirection = Regex("^$PLEASE([0-9]{1,3}|[가-힣]{1,6}?)(퍼센트|프로|%)?으?로" +
            "(?:올려|내려|높여|낮춰|키워|줄여)$REQUEST$")
        private val cancel = Regex("^(?:취소(?:해)?|됐어|아니(?:야)?|그냥둬|그대로둬|하지마|그만|괜찮아)$REQUEST$")
        private val sinoNumber = Regex("^([일이삼사오육칠팔구])?십([일이삼사오육칠팔구])?$")
        private val digits = listOf("일", "이", "삼", "사", "오", "육", "칠", "팔", "구")
        private val nativeDigits = listOf("하나", "둘", "셋", "넷", "다섯", "여섯", "일곱", "여덟", "아홉")
        private val shortenedDigits = listOf("한", "두", "세", "네")
        private val nativeTens = listOf("열", "스물", "서른", "마흔", "쉰", "예순", "일흔", "여든", "아흔")

        private fun normalize(utterance: String): String = Normalizer.normalize(utterance, Normalizer.Form.NFKC)
            .filterNot(Char::isWhitespace).trimEnd('.', '!', '?', '。')

        fun isWakeWord(utterance: String): Boolean = wakeWord.matches(normalize(utterance))

        fun parse(utterance: String): VoiceCommand? {
            val text = normalize(utterance)
            if (wakeWord.matches(text)) return Wake
            val command = text.replaceFirst(wakePrefix, "").replaceFirst(lead, "")
            // Require a complete request. A verb inside a negation or a longer sentence cannot act.
            return when {
                play.matches(command) || playMusic.matches(command) -> Music.PLAY
                pause.matches(command) || stopMusic.matches(command) -> Music.PAUSE
                next.matches(command) || nextTrackAction.matches(command) || skip.matches(command) -> Music.NEXT
                previous.matches(command) -> Music.PREVIOUS
                home.matches(command) -> NavigateHome
                otherDestination.matches(command) -> UnsupportedDestination
                // In road noise the recognizer can return exactly "음악 올려" for "음악 볼륨".
                // Ask once instead of raising playback volume from this ambiguous pair.
                command == "음악올려" -> AskVolume
                musicLouder.matches(command) -> AdjustVolume(up = true)
                musicQuieter.matches(command) -> AdjustVolume(up = false)
                directionOnly.matches(command) -> parseVolume(command)
                volumePrefix.containsMatchIn(command) -> parseVolume(command.replaceFirst(volumePrefix, ""))
                else -> null
            }
        }

        private fun parseVolume(text: String): VoiceCommand? = when {
            text == "이" -> null // A dangling subject particle is ambiguous.
            text.isEmpty() || volumeRequest.matches(text) || unclearLevel.matches(text) -> AskVolume
            query.matches(text) || readVolume.matches(text) -> GetVolume
            volumeUp.matches(text) -> AdjustVolume(up = true)
            volumeDown.matches(text) -> AdjustVolume(up = false)
            else -> parseLevel(text)
        }

        fun isCancellation(text: String): Boolean = cancel.matches(normalize(text))

        // Bare numbers are meaningful only for the one reply to the percentage question.
        fun parseVolumeReply(utterance: String): SetVolume? =
            parseLevel(normalize(utterance).replaceFirst(volumePrefix, ""))

        private fun parseLevel(text: String): SetVolume? {
            if (unclearLevel.matches(text)) return null
            val match = levelDirection.matchEntire(text) ?: level.matchEntire(text) ?: return null
            val amount = match.groupValues[1]
            // "네" is also an acknowledgement. Only accept the short forms with an explicit unit.
            if (amount in shortenedDigits && match.groupValues[2].isEmpty()) return null
            val percent = amount.toIntOrNull() ?: koreanNumber(amount) ?: return null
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
