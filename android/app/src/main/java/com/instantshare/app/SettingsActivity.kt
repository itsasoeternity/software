package com.instantshare.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import java.io.FileOutputStream
import kotlin.math.roundToInt

/** Edit style, branding, event and connection settings. Built in code to keep it in one file. */
class SettingsActivity : Activity() {
    private val engine get() = App.engine
    private val s get() = engine.settings
    private lateinit var root: LinearLayout
    private val sliders = mutableMapOf<String, Pair<SeekBar, TextView>>()
    private lateinit var grayscale: CheckBox
    private lateinit var logoPreview: ImageView

    private data class SliderSpec(val key: String, val label: String, val min: Float, val max: Float, val step: Float)
    private val specs = listOf(
        SliderSpec("brightness", "Brightness", 0.5f, 1.6f, 0.01f),
        SliderSpec("contrast", "Contrast", 0.6f, 1.6f, 0.01f),
        SliderSpec("saturation", "Saturation", 0f, 2f, 0.01f),
        SliderSpec("warmth", "Warmth", -40f, 40f, 1f),
        SliderSpec("sharpen", "Sharpen", 0f, 2f, 0.1f),
        SliderSpec("vignette", "Vignette", 0f, 1f, 0.05f),
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(24)) }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(root) })
        build()
    }

    private fun build() {
        root.removeAllViews()
        sliders.clear()
        root.addView(TextView(this).apply {
            text = "Settings"; textSize = 22f; setTextColor(getColor(R.color.ink)); setPadding(dp(4), 0, 0, dp(10))
            paint.isFakeBoldText = true
        })

        // ---------- Edit style
        card("AUTO-EDIT STYLE") {
            val grid = GridLayout(this).apply { columnCount = 2 }
            for ((key, v) in Presets.all) {
                grid.addView(Button(this).apply {
                    text = v.first; isAllCaps = false; textSize = 14f
                    setBackgroundResource(if (key == s.preset) R.drawable.btn_accent else R.drawable.btn_plain)
                    setTextColor(if (key == s.preset) 0xFFFFFFFF.toInt() else getColor(R.color.ink))
                    stateListAnimator = null
                    layoutParams = GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED, 1f), GridLayout.spec(GridLayout.UNDEFINED, 1f))
                        .apply { width = 0; setMargins(dp(3), dp(3), dp(3), dp(3)) }
                    setOnClickListener { s.preset = key; build(); toast("New photos will use “${v.first}”") }
                })
            }
            it.addView(grid)
            it.addView(muted("Every new photo gets this edit automatically. Fine-tune it below."))
        }

        card("FINE-TUNE") {
            val e = s.currentEdit()
            val values = mapOf("brightness" to e.brightness, "contrast" to e.contrast, "saturation" to e.saturation,
                "warmth" to e.warmth, "sharpen" to e.sharpen, "vignette" to e.vignette)
            for (sp in specs) {
                val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, dp(4)) }
                row.addView(TextView(this).apply { text = sp.label; setTextColor(getColor(R.color.ink)); layoutParams = LinearLayout.LayoutParams(dp(96), -2) })
                val steps = ((sp.max - sp.min) / sp.step).roundToInt()
                val valueText = TextView(this).apply { setTextColor(getColor(R.color.muted)); gravity = Gravity.END; layoutParams = LinearLayout.LayoutParams(dp(48), -2) }
                val bar = SeekBar(this).apply {
                    max = steps
                    progress = ((values[sp.key]!! - sp.min) / sp.step).roundToInt().coerceIn(0, steps)
                    layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(b: SeekBar, p: Int, fromUser: Boolean) { valueText.text = fmt(sp.min + p * sp.step) }
                        override fun onStartTrackingTouch(b: SeekBar) {}
                        override fun onStopTrackingTouch(b: SeekBar) = saveCustom()
                    })
                }
                valueText.text = fmt(sp.min + bar.progress * sp.step)
                sliders[sp.key] = bar to valueText
                row.addView(bar); row.addView(valueText)
                it.addView(row)
            }
            grayscale = CheckBox(this).apply { text = "Black & white"; isChecked = e.grayscale; setOnCheckedChangeListener { _, _ -> saveCustom() } }
            it.addView(grayscale)
            it.addView(plainButton("Reset to preset") { s.custom = null; build() })
        }

        // ---------- Branding
        card("BRANDING") {
            it.addView(label("Watermark text (bottom-right)"))
            it.addView(input(s.watermarkText, "e.g. Rina & Adi · 07.12.2026") { v -> s.watermarkText = v })
            it.addView(label("Logo (top-left; PNG with transparent background works best)"))
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            logoPreview = ImageView(this).apply { layoutParams = LinearLayout.LayoutParams(dp(56), dp(44)); scaleType = ImageView.ScaleType.FIT_CENTER }
            if (engine.logoFile.exists()) logoPreview.setImageBitmap(BitmapFactory.decodeFile(engine.logoFile.path))
            row.addView(logoPreview)
            row.addView(plainButton("Choose logo") {
                startActivityForResult(Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE), REQ_LOGO)
            })
            row.addView(CheckBox(this).apply { text = "Use logo"; isChecked = s.useLogo; setOnCheckedChangeListener { _, c -> s.useLogo = c } })
            it.addView(row)
        }

        // ---------- Event
        card("EVENT") {
            it.addView(label("Event name"))
            it.addView(input(s.eventName, "My Event") { v -> s.eventName = v })
            it.addView(muted("A new name starts a new event with its own gallery. Old events stay on the phone."))
            it.addView(label("Photo size (long edge, pixels)"))
            it.addView(input(s.maxSize.toString(), "2400", number = true) { v -> v.toIntOrNull()?.let { n -> s.maxSize = n } })
            it.addView(label("JPEG quality (50–100)"))
            it.addView(input(s.quality.toString(), "90", number = true) { v -> v.toIntOrNull()?.let { n -> s.quality = n } })
            it.addView(CheckBox(this).apply { text = "Also save edited photos to this phone's gallery"; isChecked = s.saveToGallery; setOnCheckedChangeListener { _, c -> s.saveToGallery = c } })
        }

        // ---------- Guests
        card("HOW GUESTS OPEN PHOTOS") {
            it.addView(muted("Turn on this phone's Wi-Fi hotspot (or use the venue Wi-Fi) and let guests join it. " +
                "The QR codes then point to this phone: ${engine.baseUrl()}"))
            it.addView(label("Public link address (optional)"))
            it.addView(input(s.publicUrl, "https://… (from a tunnel, so guests can use mobile data)") { v -> s.publicUrl = v })
            it.addView(label("Web server port"))
            it.addView(input(s.port.toString(), "8080", number = true) { v -> v.toIntOrNull()?.let { n -> if (n != s.port) { s.port = n; engine.restartServers() } } })
        }

        // ---------- Camera
        card("CONNECT THE CAMERA") {
            it.addView(muted("USB cable: plug the camera into the phone with a USB-C OTG cable. Set the camera's USB mode to " +
                "PTP / MTP, or on Sony to “PC Remote” (Still Img. Save Dest: PC+Camera). Shoot JPEG or RAW+JPEG.\n\n" +
                "Status: ${engine.cameraStatus}"))
            it.addView(plainButton("Look for USB camera again") { engine.usb.scan(); toast(engine.cameraStatus) })

            it.addView(CheckBox(this).apply {
                text = "Camera Wi-Fi (FTP transfer)"; isChecked = s.ftpEnabled
                setOnCheckedChangeListener { _, c -> s.ftpEnabled = c; engine.restartServers() }
            })
            it.addView(muted("In the camera's FTP settings use: host ${Net.localIp() ?: "(connect to Wi-Fi first)"}, " +
                "port ${s.ftpPort}, passive mode ON, the user and password below. Connect the camera to this phone's hotspot."))
            it.addView(label("FTP user"))
            it.addView(input(s.ftpUser, "camera") { v -> if (v != s.ftpUser) { s.ftpUser = v; engine.restartServers() } })
            it.addView(label("FTP password"))
            it.addView(input(s.ftpPass, "camera") { v -> if (v != s.ftpPass) { s.ftpPass = v; engine.restartServers() } })

            it.addView(CheckBox(this).apply {
                text = "Import new photos from the phone's gallery"; isChecked = s.galleryImport
                setOnCheckedChangeListener { _, c ->
                    if (c) requestPermissions(arrayOf(if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE), 2)
                    engine.setGalleryImport(c)
                }
            })
            it.addView(muted("For the camera maker's app (Sony Creators' App, Canon Camera Connect, Nikon SnapBridge, Fujifilm XApp) " +
                "with automatic transfer turned on. Choose “Allow all” when asked for photo access."))
            it.addView(label("Only from folders containing (optional)"))
            it.addView(input(s.galleryFolder, "e.g. Creators, Camera Connect, SnapBridge") { v -> s.galleryFolder = v })
        }

        card("") {
            it.addView(plainButton("Stop sharing and close the app") {
                startService(Intent(this, ShareService::class.java).setAction(ShareService.ACTION_STOP))
                finishAffinity()
            })
        }
    }

    private fun saveCustom() {
        fun v(k: String): Float { val sp = specs.first { it.key == k }; return sp.min + sliders[k]!!.first.progress * sp.step }
        s.custom = Edit(v("brightness"), v("contrast"), v("saturation"), v("warmth"), v("sharpen"), v("vignette"), grayscale.isChecked)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (requestCode != REQ_LOGO || resultCode != RESULT_OK) return
        runCatching {
            val bmp = contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it) }!!
            FileOutputStream(engine.logoFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            s.useLogo = true
            build()
            toast("Logo saved")
        }.onFailure { toast("Could not read that image") }
    }

    // ---------- small UI helpers
    private fun card(title: String, body: (LinearLayout) -> Unit) {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.card)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
        }
        if (title.isNotEmpty()) c.addView(TextView(this).apply {
            text = title; textSize = 12f; letterSpacing = 0.05f; setTextColor(getColor(R.color.muted)); setPadding(0, 0, 0, dp(8))
        })
        body(c)
        root.addView(c)
    }

    private fun label(t: String) = TextView(this).apply {
        text = t; setTextColor(getColor(R.color.ink)); textSize = 14f; paint.isFakeBoldText = true; setPadding(0, dp(10), 0, dp(4))
    }

    private fun muted(t: String) = TextView(this).apply { text = t; setTextColor(getColor(R.color.muted)); textSize = 13f; setPadding(0, dp(6), 0, dp(4)) }

    private fun input(value: String, hint: String, number: Boolean = false, onDone: (String) -> Unit) = EditText(this).apply {
        setText(value); this.hint = hint; setSingleLine()
        inputType = if (number) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
        setOnFocusChangeListener { _, has -> if (!has) onDone(text.toString()) }
        setOnEditorActionListener { _, _, _ -> onDone(text.toString()); false }
        tag = onDone
    }

    private fun plainButton(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; setBackgroundResource(R.drawable.btn_plain); setTextColor(getColor(R.color.ink)); stateListAnimator = null
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8); marginEnd = dp(8) }
        setPadding(dp(14), 0, dp(14), 0)
        setOnClickListener { onClick() }
    }

    /** Save any text field the user is still typing in. */
    override fun onPause() {
        saveAllInputs(root)
        super.onPause()
    }

    @Suppress("UNCHECKED_CAST")
    private fun saveAllInputs(v: View) {
        if (v is EditText) (v.tag as? (String) -> Unit)?.invoke(v.text.toString())
        if (v is ViewGroup) for (i in 0 until v.childCount) saveAllInputs(v.getChildAt(i))
    }

    private fun fmt(f: Float) = "%.2f".format(java.util.Locale.US, f).trimEnd('0').trimEnd('.').ifEmpty { "0" }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()
    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_SHORT).show()

    companion object { const val REQ_LOGO = 20 }
}
