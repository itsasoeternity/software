package com.instantshare.app

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns

/** Lets other apps (WhatsApp, Gmail, Bluetooth...) read an edited photo when the operator taps Share. */
class PhotoProvider : ContentProvider() {
    companion object {
        fun uri(ctx: android.content.Context, p: Photo): Uri =
            Uri.parse("content://${ctx.packageName}.photos/${p.id}/${p.event}-${p.id}.jpg")
    }

    private fun photo(uri: Uri) = uri.pathSegments.firstOrNull()?.let { App.engine.store.get(it) }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        val p = photo(uri) ?: return null
        return ParcelFileDescriptor.open(App.engine.store.editedFile(p), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? {
        val p = photo(uri) ?: return null
        val f = App.engine.store.editedFile(p)
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(cols).apply {
            addRow(cols.map { if (it == OpenableColumns.SIZE) f.length() else if (it == OpenableColumns.DISPLAY_NAME) "${p.event}-${p.id}.jpg" else null })
        }
    }

    override fun getType(uri: Uri) = "image/jpeg"
    override fun onCreate() = true
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
