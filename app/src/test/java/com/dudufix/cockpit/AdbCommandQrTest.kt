package com.dudufix.cockpit

import com.dudufix.cockpit.receiver.AdbConfigReceiver
import com.dudufix.cockpit.ui.AdbCommandFormat
import com.dudufix.cockpit.ui.AdbQrPreset
import com.dudufix.cockpit.ui.InterfaceIpv4Candidate
import com.dudufix.cockpit.ui.QrBitMatrix
import com.dudufix.cockpit.ui.buildAdbSetupCommand
import com.dudufix.cockpit.ui.encodeQrBitMatrix
import com.dudufix.cockpit.ui.selectPreferredLanIpv4
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbCommandQrTest {

    @Test
    fun buildsExactCommandsForEveryPresetAndShellFormat() {
        val pkg = "com.dudufix.cockpit"

        assertEquals(
            "adb shell pm grant com.dudufix.cockpit android.permission.WRITE_SECURE_SETTINGS",
            buildAdbSetupCommand(pkg, AdbQrPreset.ACCESSIBILITY_SELF_HEAL, AdbCommandFormat.ADB_SHELL)
        )
        assertEquals(
            "pm grant com.dudufix.cockpit android.permission.WRITE_SECURE_SETTINGS",
            buildAdbSetupCommand(pkg, AdbQrPreset.ACCESSIBILITY_SELF_HEAL, AdbCommandFormat.LOCAL_SHELL)
        )

        val fullAdb = buildAdbSetupCommand(pkg, AdbQrPreset.FULL_FYT_SETUP, AdbCommandFormat.ADB_SHELL)
        val fullShell = buildAdbSetupCommand(pkg, AdbQrPreset.FULL_FYT_SETUP, AdbCommandFormat.LOCAL_SHELL)
        assertEquals("adb shell \"$fullShell\"", fullAdb)
        assertTrue(fullShell.contains("pm grant $pkg android.permission.WRITE_SECURE_SETTINGS"))
        assertTrue(fullShell.contains("appops set $pkg SYSTEM_ALERT_WINDOW allow"))
        assertTrue(fullShell.contains("dumpsys deviceidle whitelist +$pkg"))
        assertTrue(fullShell.contains("settings put global enable_freeform_support 1"))
        assertTrue(fullShell.contains("settings put global force_resizable_activities 1"))

        assertEquals(
            AdbConfigReceiver.ADB_SET_TOKEN_COMMAND_TEMPLATE,
            buildAdbSetupCommand(BuildConfig.APPLICATION_ID, AdbQrPreset.GITHUB_REPORT_TOKEN, AdbCommandFormat.ADB_SHELL)
        )
        val githubLocal = buildAdbSetupCommand(BuildConfig.APPLICATION_ID, AdbQrPreset.GITHUB_REPORT_TOKEN, AdbCommandFormat.LOCAL_SHELL)
        assertEquals(
            AdbConfigReceiver.ADB_SET_TOKEN_COMMAND_TEMPLATE.removePrefix("adb shell "),
            githubLocal
        )

        for (preset in AdbQrPreset.entries) {
            val localCmd = buildAdbSetupCommand(pkg, preset, AdbCommandFormat.LOCAL_SHELL)
            assertFalse("Local shell command must not start with adb: $localCmd", localCmd.startsWith("adb "))
        }
    }

    @Test
    fun encodesAndDecodesEveryPresetCommandRoundTripWithZxingReader() {
        val reader = QRCodeReader()
        val hints = mapOf(DecodeHintType.CHARACTER_SET to "UTF-8")

        for (preset in AdbQrPreset.entries) {
            for (format in AdbCommandFormat.entries) {
                val cmd = buildAdbSetupCommand("com.dudufix.cockpit", preset, format)
                val matrix = encodeQrBitMatrix(cmd, quietZoneModules = 4)
                val bitmap = BinaryBitmap(HybridBinarizer(QrMatrixLuminanceSource(matrix, scale = 4)))
                val decoded = reader.decode(bitmap, hints)
                assertEquals("Round-trip mismatch for $preset/$format", cmd, decoded.text)
            }
        }
    }

    @Test
    fun enforcesFourModuleLightQuietZoneAroundQrMatrix() {
        val cmd = buildAdbSetupCommand(
            "com.dudufix.cockpit",
            AdbQrPreset.ACCESSIBILITY_SELF_HEAL,
            AdbCommandFormat.ADB_SHELL
        )
        val quiet = 4
        val matrix = encodeQrBitMatrix(cmd, quietZoneModules = quiet)
        assertTrue(matrix.size >= 21 + quiet * 2)
        for (i in 0 until matrix.size) {
            for (margin in 0 until quiet) {
                assertFalse("Top quiet zone must be light at ($i,$margin)", matrix.isDark(i, margin))
                assertFalse(
                    "Bottom quiet zone must be light at ($i,${matrix.size - 1 - margin})",
                    matrix.isDark(i, matrix.size - 1 - margin)
                )
                assertFalse("Left quiet zone must be light at ($margin,$i)", matrix.isDark(margin, i))
                assertFalse(
                    "Right quiet zone must be light at (${matrix.size - 1 - margin},$i)",
                    matrix.isDark(matrix.size - 1 - margin, i)
                )
            }
        }
    }

    @Test
    fun selectsPreferredLanIpv4WhileFilteringLoopbackCellularAndTunnelInterfaces() {
        val candidates = listOf(
            InterfaceIpv4Candidate("lo", "127.0.0.1", isLoopback = true, isSiteLocal = false),
            InterfaceIpv4Candidate("rmnet_data0", "10.42.1.8", isLoopback = false, isSiteLocal = true),
            InterfaceIpv4Candidate("tun0", "10.8.0.2", isLoopback = false, isSiteLocal = true),
            InterfaceIpv4Candidate("wlan0", "169.254.1.5", isLoopback = false, isSiteLocal = false, isLinkLocal = true),
            InterfaceIpv4Candidate("wlan0", "192.168.0.24", isLoopback = false, isSiteLocal = true)
        )
        assertEquals("192.168.0.24", selectPreferredLanIpv4(candidates))

        val onlyExcluded = listOf(
            InterfaceIpv4Candidate("lo", "127.0.0.1", isLoopback = true, isSiteLocal = false),
            InterfaceIpv4Candidate("rmnet0", "10.0.0.2", isLoopback = false, isSiteLocal = true),
            InterfaceIpv4Candidate("dummy0", "192.168.50.1", isLoopback = false, isSiteLocal = true),
            InterfaceIpv4Candidate("wlan0", "169.254.10.20", isLoopback = false, isSiteLocal = false, isLinkLocal = true)
        )
        assertNull(selectPreferredLanIpv4(onlyExcluded))
    }

    @Test
    fun rejectsMalformedPackageNamesInCommandBuilder() {
        for (badPkg in listOf("com.dudufix; rm -rf /", "bad pkg", "singleword")) {
            val thrown = runCatching {
                buildAdbSetupCommand(badPkg, AdbQrPreset.ACCESSIBILITY_SELF_HEAL, AdbCommandFormat.ADB_SHELL)
            }.exceptionOrNull()
            assertTrue(
                "Expected IllegalArgumentException for '$badPkg' but got $thrown",
                thrown is IllegalArgumentException
            )
        }
    }

    private class QrMatrixLuminanceSource(
        private val qr: QrBitMatrix,
        private val scale: Int
    ) : LuminanceSource(qr.size * scale, qr.size * scale) {
        private val pixels = ByteArray(width * height) { idx ->
            val x = (idx % width) / scale
            val y = (idx / width) / scale
            if (qr.isDark(x, y)) 0x00.toByte() else 0xFF.toByte()
        }

        override fun getRow(y: Int, row: ByteArray?): ByteArray {
            val out = if (row != null && row.size >= width) row else ByteArray(width)
            System.arraycopy(pixels, y * width, out, 0, width)
            return out
        }

        override fun getMatrix(): ByteArray = pixels
    }
}
