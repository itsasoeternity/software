package com.instantshare.app

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.io.InputStream
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * The heart of the app: every photo source (USB camera, FTP, phone gallery, manual pick)
 * hands files to [ingest]; they are edited one at a time and the UI is told.
 */
class Engine(val ctx: Context) {
    val settings = Settings(ctx)
    val store = PhotoStore(ctx)
    val logoFile = File(ctx.filesDir, "logo.png")

    interface Listener {
        fun onPhotoAdded(p: Photo) {}
        fun onPhotoUpdated(p: Photo) {}
        fun onPhotoRemoved(id: String) {}
        fun onStatusChanged() {}
        fun onError(message: String) {}
    }

    private val listeners = CopyOnWriteArraySet<Listener>()
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val random = SecureRandom()

    @Volatile var processing: String? = null
    @Volatile var cameraStatus: String = "No camera connected"
    @Volatile var ftpStatus: String = ""

    private var web: WebServer? = null
    private var ftp: FtpServer? = null
    val usb by lazy { UsbCameraManager(ctx, this) }
    private val gallery by lazy { GalleryWatcher(ctx, this) }
    private var started = false

    fun addListener(l: Listener) = listeners.add(l)
    fun removeListener(l: Listener) = listeners.remove(l)
    private fun emit(f: (Listener) -> Unit) = main.post { listeners.forEach(f) }
    fun statusChanged() = emit { it.onStatusChanged() }
    fun error(msg: String) { Log.w(TAG, msg); emit { it.onError(msg) } }

    // ---------------------------------------------------------------- lifecycle
    @Synchronized fun start() {
        if (started) return
        started = true
        restartServers()
        usb.start()
        if (settings.galleryImport) gallery.start()
    }

    @Synchronized fun stop() {
        started = false
        web?.stop(); web = null
        ftp?.stop(); ftp = null
        usb.stop()
        gallery.stop()
    }

    /** Apply network settings (port, FTP) after they changed. */
    @Synchronized fun restartServers() {
        web?.stop()
        web = WebServer(this, settings.port).also {
            runCatching { it.start() }.onFailure { e -> error("Web server could not start on port ${settings.port}: ${e.message}") }
        }
        ftp?.stop(); ftp = null
        if (settings.ftpEnabled) {
            ftp = FtpServer(this, settings.ftpPort, settings.ftpUser, settings.ftpPass).also {
                runCatching { it.start() }.onFailure { e -> error("FTP server could not start: ${e.message}") }
            }
        }
        ftpStatus = if (settings.ftpEnabled) "ftp://${Net.localIp() ?: "?"}:${settings.ftpPort}" else ""
        statusChanged()
    }

    fun setGalleryImport(on: Boolean) { settings.galleryImport = on; if (on) gallery.start() else gallery.stop() }

    // ---------------------------------------------------------------- URLs
    fun baseUrl(): String = settings.publicUrl.ifEmpty { "http://${Net.localIp() ?: "localhost"}:${settings.port}" }
    fun photoUrl(p: Photo) = "${baseUrl()}/p/${p.id}"
    fun galleryUrl() = "${baseUrl()}/e/${settings.eventSlug()}"

    // ---------------------------------------------------------------- photos
    fun currentPhotos(): List<Photo> = store.forEvent(settings.eventSlug())

    fun tempFile(): File = File.createTempFile("in-", ".tmp", ctx.cacheDir)

    /** Copy a stream to a temp file and ingest it. */
    fun ingest(input: InputStream, name: String) {
        val tmp = tempFile()
        tmp.outputStream().use { input.copyTo(it) }
        ingest(tmp, name)
    }

    /** Takes ownership of [file] (it is moved), then edits it in the background. */
    fun ingest(file: File, name: String) {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in PHOTO_EXT) {
            Log.i(TAG, "Skipping $name (not JPEG/HEIC/PNG)")
            file.delete()
            return
        }
        worker.execute {
            val started = System.currentTimeMillis()
            val id = newId()
            val slug = settings.eventSlug()
            val photo = Photo(id, slug, settings.eventName, name, "$id.$ext", System.currentTimeMillis(), settings.preset)
            val orig = store.originalFile(photo)
            if (!file.renameTo(orig)) { file.copyTo(orig, true); file.delete() }
            processing = name; statusChanged()
            try {
                render(photo, settings.currentEdit())
                store.add(photo)
                if (settings.saveToGallery) saveToGallery(photo)
                Log.i(TAG, "Edited $name in ${System.currentTimeMillis() - started} ms -> ${photoUrl(photo)}")
                emit { it.onPhotoAdded(photo) }
            } catch (t: Throwable) {
                orig.delete()
                error("Could not edit $name: ${t.message}")
            } finally {
                processing = null; statusChanged()
            }
        }
    }

    fun reprocess(p: Photo) = worker.execute {
        processing = p.name; statusChanged()
        try {
            render(p, settings.currentEdit())
            p.preset = settings.preset
            p.version++
            store.update(p)
            emit { it.onPhotoUpdated(p) }
        } catch (t: Throwable) {
            error("Could not re-edit ${p.name}: ${t.message}")
        } finally {
            processing = null; statusChanged()
        }
    }

    fun delete(p: Photo) = worker.execute {
        store.remove(p)
        emit { it.onPhotoRemoved(p.id) }
    }

    private fun render(p: Photo, edit: Edit) {
        val logo = if (settings.useLogo && logoFile.exists()) BitmapFactory.decodeFile(logoFile.path) else null
        try {
            PhotoEditor.process(
                store.originalFile(p), store.editedFile(p), store.thumbFile(p),
                PhotoEditor.Options(edit, settings.maxSize, settings.quality, settings.watermarkText, logo),
            )
        } finally {
            logo?.recycle()
        }
    }

    /** Also put a copy in the phone's Photos app under Pictures/InstantShare/<event>. */
    private fun saveToGallery(p: Photo) = runCatching {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "${p.event}-${p.id}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$GALLERY_FOLDER/${p.eventName.replace('/', '-')}")
        }
        val uri = ctx.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching
        ctx.contentResolver.openOutputStream(uri)?.use { out -> store.editedFile(p).inputStream().use { it.copyTo(out) } }
    }.onFailure { Log.w(TAG, "Saving to gallery failed", it) }

    private fun newId(): String {
        val b = ByteArray(5).also(random::nextBytes)
        return b.joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val TAG = "InstantShare"
        const val GALLERY_FOLDER = "InstantShare"
        val PHOTO_EXT = setOf("jpg", "jpeg", "png", "heic", "heif", "hif", "webp")
    }
}
