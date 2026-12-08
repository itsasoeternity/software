package com.instantshare.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.*

class MainActivity : Activity(), Engine.Listener {
    private val engine get() = App.engine
    private var selectedId: String? = null
    private var eventMode = false
    private var shownQr: String? = null

    private lateinit var preview: ImageView
    private lateinit var qr: ImageView
    private lateinit var strip: LinearLayout
    private lateinit var follow: CheckBox

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // The phone usually sits on the camera's hot-shoe showing the QR, so keep the screen on.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        preview = findViewById(R.id.preview)
        qr = findViewById(R.id.qr)
        strip = findViewById(R.id.strip)
        follow = findViewById(R.id.follow)

        findViewById<Button>(R.id.settingsBtn).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        findViewById<Button>(R.id.addBtn).setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true).addCategory(Intent.CATEGORY_OPENABLE), REQ_PICK)
        }
        findViewById<Button>(R.id.reBtn).setOnClickListener { selected()?.let { engine.reprocess(it); toast("Re-editing with “${Presets.label(engine.settings.preset)}”") } }
        findViewById<Button>(R.id.delBtn).setOnClickListener {
            val p = selected() ?: return@setOnClickListener
            AlertDialog.Builder(this).setMessage("Delete this photo? Its QR link will stop working.")
                .setPositiveButton("Delete") { _, _ -> engine.delete(p) }.setNegativeButton("Cancel", null).show()
        }
        findViewById<Button>(R.id.segPhoto).setOnClickListener { eventMode = false; renderQr() }
        findViewById<Button>(R.id.segEvent).setOnClickListener { eventMode = true; renderQr() }
        findViewById<Button>(R.id.shareBtn).setOnClickListener { sharePhoto() }
        findViewById<Button>(R.id.waBtn).setOnClickListener { currentUrl()?.let { openWhatsApp(it) } }
        findViewById<Button>(R.id.copyBtn).setOnClickListener {
            currentUrl()?.let {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("link", it))
                toast("Link copied")
            }
        }
        qr.setOnClickListener { showBigQr() }

        askPermissions()
        ShareService.start(this)
        handleUsbIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleUsbIntent(intent)
    }

    @Suppress("DEPRECATION")
    private fun handleUsbIntent(i: Intent?) {
        if (i?.action != UsbManager.ACTION_USB_DEVICE_ATTACHED) return
        val d: UsbDevice? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            else i.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        d?.let { engine.usb.onAttached(it) }
    }

    override fun onResume() {
        super.onResume()
        engine.addListener(this)
        engine.start()
        engine.usb.scan()
        render()
    }

    override fun onPause() {
        engine.removeListener(this)
        super.onPause()
    }

    private fun askPermissions() {
        val want = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) want += Manifest.permission.POST_NOTIFICATIONS
        if (engine.settings.galleryImport) want += if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
        val missing = want.filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    // ------------------------------------------------------------ rendering
    private fun photos() = engine.currentPhotos()
    private fun selected(): Photo? = photos().let { list -> list.find { it.id == selectedId } ?: list.firstOrNull()?.also { selectedId = it.id } }

    private fun render() {
        val list = photos()
        findViewById<TextView>(R.id.title).text = engine.settings.eventName
        findViewById<TextView>(R.id.count).text = if (list.isEmpty()) "" else "${list.size} PHOTOS"
        renderStatus()

        val p = selected()
        findViewById<View>(R.id.empty).visibility = if (p == null) View.VISIBLE else View.GONE
        preview.visibility = if (p == null) View.GONE else View.VISIBLE
        listOf(R.id.reBtn, R.id.delBtn).forEach { findViewById<View>(it).visibility = if (p == null) View.GONE else View.VISIBLE }
        if (p != null) preview.setImageBitmap(BitmapFactory.decodeFile(engine.store.editedFile(p).path, BitmapFactory.Options().apply { inSampleSize = 2 }))

        strip.removeAllViews()
        val size = (88 * resources.displayMetrics.density).toInt()
        for (ph in list.take(100)) {
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = size / 11 }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(BitmapFactory.decodeFile(engine.store.thumbFile(ph).path, BitmapFactory.Options().apply { inSampleSize = 2 }))
                setPadding(4, 4, 4, 4)
                setBackgroundColor(if (ph.id == p?.id) getColor(R.color.accent) else 0)
                setOnClickListener { selectedId = ph.id; follow.isChecked = false; eventMode = false; render() }
            }
            strip.addView(iv)
        }
        renderQr()
    }

    private fun renderStatus() {
        val dot = findViewById<View>(R.id.dot)
        val connected = engine.cameraStatus.startsWith("📷") || engine.cameraStatus.contains("Wi-Fi")
        (dot.background.mutate() as GradientDrawable).setColor(getColor(if (connected) R.color.ok else R.color.muted))
        findViewById<TextView>(R.id.cameraStatus).text = engine.cameraStatus
        val net = buildString {
            append("Guests open photos at ${engine.baseUrl()}")
            if (engine.settings.publicUrl.isEmpty()) append("  (same Wi-Fi or this phone's hotspot)")
            if (engine.ftpStatus.isNotEmpty()) append("\nCamera FTP: ${engine.ftpStatus}")
            if (engine.settings.galleryImport) append("\nAuto-import from phone gallery: on")
        }
        findViewById<TextView>(R.id.netStatus).text = net
        val badge = findViewById<TextView>(R.id.badge)
        val proc = engine.processing
        badge.visibility = if (proc == null) View.GONE else View.VISIBLE
        badge.text = if (proc?.startsWith("Receiving") == true) "$proc…" else "Editing $proc…"
    }

    private fun currentUrl(): String? = if (eventMode) engine.galleryUrl() else selected()?.let { engine.photoUrl(it) }

    private fun renderQr() {
        val seg1 = findViewById<Button>(R.id.segPhoto)
        val seg2 = findViewById<Button>(R.id.segEvent)
        seg1.setBackgroundResource(if (!eventMode) R.drawable.seg_selected else 0)
        seg2.setBackgroundResource(if (eventMode) R.drawable.seg_selected else 0)
        seg1.setTextColor(getColor(if (!eventMode) R.color.ink else R.color.muted))
        seg2.setTextColor(getColor(if (eventMode) R.color.ink else R.color.muted))

        val url = currentUrl()
        findViewById<TextView>(R.id.qrLabel).text = when {
            eventMode -> "SCAN TO SEE ALL EVENT PHOTOS"
            url != null -> "SCAN TO GET THIS PHOTO"
            else -> "THE QR CODE APPEARS WITH THE FIRST PHOTO"
        }
        findViewById<TextView>(R.id.url).text = url ?: ""
        qr.visibility = if (url == null) View.INVISIBLE else View.VISIBLE
        if (url != null && url != shownQr) { qr.setImageBitmap(Net.qr(url)); shownQr = url }
        findViewById<Button>(R.id.shareBtn).visibility = if (!eventMode && url != null) View.VISIBLE else View.GONE
    }

    private fun showBigQr() {
        val url = currentUrl() ?: return
        val iv = ImageView(this).apply { setImageBitmap(Net.qr(url, 1000)); adjustViewBounds = true; setBackgroundColor(0xFFFFFFFF.toInt()) }
        AlertDialog.Builder(this).setView(iv).setPositiveButton("Close", null).show()
    }

    // ------------------------------------------------------------ sharing from this phone
    /** Send the actual edited JPEG with any app (WhatsApp, Telegram, Bluetooth, Gmail…). */
    private fun sharePhoto() {
        val p = selected() ?: return
        val uri = PhotoProvider.uri(this, p)
        val send = Intent(Intent.ACTION_SEND).setType("image/jpeg")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TEXT, "Your photo from ${p.eventName}")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri("photo", uri)
        startActivity(Intent.createChooser(send, "Send photo"))
    }

    private fun openWhatsApp(url: String) {
        val text = "Your photo from ${engine.settings.eventName}: $url"
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/?text=" + Uri.encode(text))))
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) return
        val uris = mutableListOf<Uri>()
        data.clipData?.let { c -> for (i in 0 until c.itemCount) uris += c.getItemAt(i).uri }
        data.data?.let { if (uris.isEmpty()) uris += it }
        Thread {
            for (u in uris) runCatching {
                val name = contentResolver.query(u, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "photo.jpg"
                contentResolver.openInputStream(u)?.use { engine.ingest(it, name) }
            }
        }.start()
        toast("Adding ${uris.size} photo(s)…")
    }

    // ------------------------------------------------------------ engine events
    override fun onPhotoAdded(p: Photo) {
        if (p.event != engine.settings.eventSlug()) return
        if (follow.isChecked || selectedId == null) { selectedId = p.id; eventMode = false }
        render()
        toast("New photo ready ✓")
    }
    override fun onPhotoUpdated(p: Photo) { if (p.id == selectedId) shownQr = null; render() }
    override fun onPhotoRemoved(id: String) { if (id == selectedId) selectedId = null; render() }
    override fun onStatusChanged() = renderStatus()
    override fun onError(message: String) = toast(message)

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    companion object { const val REQ_PICK = 10 }
}
