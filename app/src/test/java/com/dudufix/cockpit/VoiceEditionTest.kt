package com.dudufix.cockpit

import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.domain.voice.VoiceAudioHistory
import com.dudufix.cockpit.receiver.AdbConfigReceiver
import com.dudufix.cockpit.ui.AdbCommandFormat
import com.dudufix.cockpit.ui.AdbQrPreset
import com.dudufix.cockpit.ui.buildAdbSetupCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceEditionTest {
    @Test
    fun onlyTrialHasSeparateIdAndConservativeLaunchDefaults() {
        val voice = BuildConfig.BUILD_TYPE == "kwsTrial"
        assertEquals(voice, BuildConfig.VOICE_TRIAL)
        assertEquals(if (voice) "com.dudufix.cockpit.voice" else "com.dudufix.cockpit", BuildConfig.APPLICATION_ID)
        assertEquals(voice, BuildConfig.VERSION_NAME.contains("-voice."))
        val defaults = CockpitConfig()
        assertEquals(!voice, defaults.autoLaunchOnBoot)
        assertEquals(!voice, defaults.autoLaunchOnWake)
        assertEquals(!voice, defaults.autoLaunchOnAppOpen)
        assertEquals(!voice, defaults.hudEnabled)
    }

    @Test
    fun adbReceiverUsesTheInstalledIdAndTheActualClass() {
        val pkg = BuildConfig.APPLICATION_ID
        val cmd = buildAdbSetupCommand(pkg, AdbQrPreset.GITHUB_REPORT_TOKEN, AdbCommandFormat.ADB_SHELL)
        val component = cmd.substringAfter("-n ").substringBefore(' ')
        assertEquals(pkg, component.substringBefore('/'))
        val receiver = component.substringAfter('/')
        assertEquals(AdbConfigReceiver::class.java.name, if (receiver.startsWith('.')) pkg + receiver else receiver)
        assertTrue(cmd.contains("-a $pkg.ACTION_SET_GITHUB_TOKEN "))
    }

    @Test
    fun vadKeepsTheFirstSyllableAndTheTrailingHundredMilliseconds() {
        val audio = VoiceAudioHistory(24000)
        audio.append(FloatArray(24000) { it.toFloat() })
        val segment = audio.readSpeech(10000L, 5000)
        assertEquals(15400, segment.size)
        assertEquals(1200f, segment.first(), 0f)
        assertEquals(16599f, segment.last(), 0f)
    }
}
