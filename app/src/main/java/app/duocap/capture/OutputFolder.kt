package app.duocap.capture

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import java.io.FileDescriptor
import java.io.IOException

/**
 * One folder per recording: Download/DuoCap/<date_time>/. Files are written straight into
 * MediaStore (no copying afterwards) and become visible when published.
 */
class OutputFolder(private val ctx: Context, val name: String) {
    val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/DuoCap/$name"

    fun create(displayName: String, mime: String): OutputFile {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Could not create $displayName")
        val pfd = try {
            resolver.openFileDescriptor(uri, "rw")
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw IOException("Could not open $displayName", e)
        } ?: run {
            resolver.delete(uri, null, null)
            throw IOException("Could not open $displayName")
        }
        return OutputFile(ctx, uri, pfd, displayName)
    }

    fun writeText(displayName: String, text: String) {
        val f = create(displayName, "text/plain")
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(f.detachFd()).use { it.write(text.toByteArray()) }
            f.publish()
        } catch (e: Exception) {
            Log.w("OutputFolder", "writeText failed", e)
            f.delete()
        }
    }
}

class OutputFile(
    private val ctx: Context,
    val uri: Uri,
    private var pfd: ParcelFileDescriptor?,
    var name: String,
) {
    val fd: FileDescriptor get() = pfd!!.fileDescriptor
    val parcelFd: ParcelFileDescriptor get() = pfd!!

    /** Hands ownership of the descriptor to the caller (who must close it). */
    fun detachFd(): ParcelFileDescriptor = pfd!!.also { pfd = null }

    private fun closeFd() {
        try { pfd?.close() } catch (_: Exception) {}
        pfd = null
    }

    /** Makes the file visible to other apps, optionally renaming it. */
    fun publish(newName: String? = null) {
        closeFd()
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        try {
            ctx.contentResolver.update(uri, values, null, null)
        } catch (e: Exception) {
            Log.w(TAG, "publish $name failed", e)
        }
        if (newName != null && newName != name) {
            try {
                val rename = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, newName) }
                if (ctx.contentResolver.update(uri, rename, null, null) > 0) name = newName
            } catch (e: Exception) {
                Log.w(TAG, "rename $name -> $newName failed; keeping the original name", e)
            }
        }
    }

    fun delete() {
        closeFd()
        try {
            ctx.contentResolver.delete(uri, null, null)
        } catch (e: Exception) {
            Log.w(TAG, "delete $name failed", e)
        }
    }

    companion object {
        private const val TAG = "OutputFile"
    }
}
