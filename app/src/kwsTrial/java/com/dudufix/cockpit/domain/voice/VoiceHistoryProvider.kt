package com.dudufix.cockpit.domain.voice

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import com.dudufix.cockpit.BuildConfig
import java.io.FileOutputStream

/** Read-only, fixed-path snapshot for an authorized adb shell, including cold starts. */
class VoiceHistoryProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (!allowsVoiceRead(Binder.getCallingUid(), mode, uri.toString())) throw SecurityException()
        val app = checkNotNull(context).applicationContext
        return openPipeHelper(uri, MIME, null, Unit) { pipe, _, _, _, _ ->
            runCatching { FileOutputStream(pipe.fileDescriptor).use { VoiceHistory.export(app, it, includeText = uri.toString() == historyWithTextUri) } }
        }
    }

    override fun getType(uri: Uri) = MIME
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?,
                        selectionArgs: Array<out String>?) = 0

    private companion object { const val MIME = "text/tab-separated-values" }
}

internal val historyWithTextUri = "content://${BuildConfig.APPLICATION_ID}.diagnostics/history-with-text"

internal fun allowsVoiceRead(uid: Int, mode: String, uri: String): Boolean =
    (uid == 2000 || uid == 0) && mode == "r" &&
        (uri == "content://${BuildConfig.APPLICATION_ID}.diagnostics/history" || uri == historyWithTextUri)
