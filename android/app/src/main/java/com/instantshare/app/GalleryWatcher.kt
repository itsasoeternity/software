package com.instantshare.app

import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.provider.MediaStore
import android.util.Log

/**
 * Imports photos that appear in the phone's gallery while the app runs, e.g. when the camera
 * brand's own app (Sony Creators' App, Canon Camera Connect, Nikon SnapBridge, Fujifilm XApp)
 * auto-transfers every shot to the phone.
 */
class GalleryWatcher(private val ctx: Context, private val engine: Engine) {
    private var thread: HandlerThread? = null
    private var observer: ContentObserver? = null
    private var lastId = 0L
    private var startedAtSec = 0L

    @Synchronized fun start() {
        if (observer != null) return
        val t = HandlerThread("gallery-watch").apply { start() }
        thread = t
        startedAtSec = System.currentTimeMillis() / 1000 - 5
        lastId = maxId()
        val h = Handler(t.looper)
        observer = object : ContentObserver(h) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                // Debounce: brand apps write a file in several steps.
                h.removeCallbacksAndMessages(null)
                h.postDelayed({ scan() }, 800)
            }
        }
        ctx.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer!!)
    }

    @Synchronized fun stop() {
        observer?.let { ctx.contentResolver.unregisterContentObserver(it) }
        observer = null
        thread?.quitSafely(); thread = null
    }

    private fun maxId(): Long = runCatching {
        ctx.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Images.Media._ID),
            null, null, "${MediaStore.Images.Media._ID} DESC")?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: 0L
    }.getOrDefault(0L)

    private fun scan() {
        val filter = engine.settings.galleryFolder.lowercase()
        val cols = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.DATE_ADDED)
        try {
            ctx.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cols,
                "${MediaStore.Images.Media._ID} > ? AND ${MediaStore.Images.Media.DATE_ADDED} >= ?",
                arrayOf(lastId.toString(), startedAtSec.toString()), "${MediaStore.Images.Media._ID} ASC")?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    lastId = maxOf(lastId, id)
                    val name = c.getString(1) ?: continue
                    val folder = (c.getString(2) ?: "").lowercase()
                    if (folder.contains(Engine.GALLERY_FOLDER.lowercase())) continue // our own output
                    if (filter.isNotEmpty() && !folder.contains(filter)) continue
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                    ctx.contentResolver.openInputStream(uri)?.use { engine.ingest(it, name) }
                }
            }
        } catch (e: SecurityException) {
            engine.error("Allow access to photos so the app can import them from the gallery")
        } catch (e: Exception) {
            Log.w(Engine.TAG, "Gallery import failed", e)
        }
    }
}
