package com.dudufix.cockpit.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private const val EXPORTED_FILE_RETENTION_MILLIS = 24 * 60 * 60 * 1000L
private val ANDROID_BLUETOOTH_PACKAGES = listOf("com.android.bluetooth", "com.google.android.bluetooth")

/** Opens Android's device picker or file share chooser and returns any status for the UI. */
internal suspend fun shareTextFileOverBluetooth(context: Context, filename: String, text: String): String? {
    val share = withContext(Dispatchers.IO) {
        runCatching { createTextFileShareIntent(context, filename, text) }.getOrNull()
    } ?: return "보낼 파일을 만들지 못했습니다."

    val openedBluetooth = ANDROID_BLUETOOTH_PACKAGES.any { pkg ->
        runCatching {
            context.startActivity(Intent(share).setPackage(pkg))
        }.isSuccess
    }
    if (openedBluetooth) return null

    return runCatching {
        context.startActivity(Intent.createChooser(share, "파일 공유"))
        "파일 공유 화면에서 블루투스를 선택해 주세요."
    }.getOrElse { "파일 공유 화면을 열지 못했습니다." }
}

private fun createTextFileShareIntent(context: Context, filename: String, text: String): Intent {
    val folder = File(context.cacheDir, "pip-diagnostic-exports").apply { mkdirs() }
    val cutoff = System.currentTimeMillis() - EXPORTED_FILE_RETENTION_MILLIS
    folder.listFiles { file -> file.isFile && file.lastModified() < cutoff }
        ?.forEach { it.delete() }
    val file = File.createTempFile("dudufix-export-", ".txt", folder)
    file.writeText(text, Charsets.UTF_8)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file, filename)
    return Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(filename, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
