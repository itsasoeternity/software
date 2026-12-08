package com.instantshare.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Finds a camera plugged into the phone's USB port, opens a PTP session and downloads
 * every new photo as soon as it is taken.
 *
 *  - Sony (in "PC Remote" USB mode): uses Sony's remote protocol; each shot arrives as object 0xFFFFC001.
 *  - Canon EOS: switches the camera to remote/event mode and listens for "object added" events.
 *  - Everything else (Nikon, Fujifilm, Panasonic, Olympus, older Canon...): polls the card's photo list.
 */
class UsbCameraManager(private val ctx: Context, private val engine: Engine) {
    private val usb = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
    @Volatile private var worker: Thread? = null
    @Volatile private var running = false
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val device = deviceFrom(intent)
            when (intent.action) {
                ACTION_PERMISSION -> if (device != null && usb.hasPermission(device)) connect(device)
                    else status("Camera found, but USB permission was refused. Unplug and plug in again.")
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> device?.let { onAttached(it) }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> { disconnect(); status("Camera unplugged") }
            }
        }
    }

    fun start() {
        if (!registered) {
            val f = IntentFilter().apply {
                addAction(ACTION_PERMISSION)
                addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            }
            // The flag is ignored before Android 13; system USB broadcasts still arrive.
            ctx.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED)
            registered = true
        }
        scan()
    }

    fun stop() {
        disconnect()
        if (registered) { runCatching { ctx.unregisterReceiver(receiver) }; registered = false }
    }

    /** Look for an already-plugged-in camera. */
    fun scan() {
        if (worker != null) return
        val cam = usb.deviceList.values.firstOrNull { ptpInterface(it) != null }
        if (cam == null) { status("No USB camera. Plug in the camera (USB mode: PTP / PC Remote)"); return }
        onAttached(cam)
    }

    fun onAttached(device: UsbDevice) {
        if (ptpInterface(device) == null || worker != null) return
        if (usb.hasPermission(device)) connect(device)
        else {
            status("Camera found. Allow USB access…")
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pi = PendingIntent.getBroadcast(ctx, 0, Intent(ACTION_PERMISSION).setPackage(ctx.packageName), flags)
            usb.requestPermission(device, pi)
        }
    }

    private fun ptpInterface(d: UsbDevice): UsbInterface? =
        (0 until d.interfaceCount).map { d.getInterface(it) }.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE }

    @Suppress("DEPRECATION")
    private fun deviceFrom(i: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        else i.getParcelableExtra(UsbManager.EXTRA_DEVICE)

    private fun status(s: String) { engine.cameraStatus = s; engine.statusChanged() }

    @Synchronized private fun disconnect() {
        running = false
        worker?.interrupt()
        worker = null
    }

    @Synchronized private fun connect(device: UsbDevice) {
        if (worker != null) return
        running = true
        worker = Thread({ session(device) }, "usb-camera").apply { start() }
    }

    // ------------------------------------------------------------ camera session
    private fun session(device: UsbDevice) {
        val intf = ptpInterface(device) ?: return
        val conn = usb.openDevice(device)
        if (conn == null) { status("Could not open the camera"); worker = null; return }
        try {
            if (!conn.claimInterface(intf, true)) throw IOException("Camera is busy (another app is using it?)")
            val cam = PtpCamera(conn, intf)
            cam.openSession()
            val model = cam.deviceInfoModel().ifBlank { device.productName ?: "Camera" }
            when (device.vendorId) {
                VENDOR_SONY -> if (!sonyRemote(cam, model)) poll(cam, model)
                VENDOR_CANON -> if (!canonEvents(cam, model)) poll(cam, model)
                else -> poll(cam, model)
            }
            cam.closeSession()
        } catch (e: InterruptedException) {
            // stopped
        } catch (e: Exception) {
            Log.w(Engine.TAG, "USB camera error", e)
            if (running) status("Camera connection lost: ${e.message}")
        } finally {
            runCatching { conn.releaseInterface(intf) }
            conn.close()
            synchronized(this) { if (worker === Thread.currentThread()) worker = null }
        }
    }

    private fun download(cam: PtpCamera, handle: Int, info: PtpCamera.ObjectInfo) {
        val name = info.filename.ifBlank { "IMG_${System.currentTimeMillis()}.JPG" }
        engine.processing = "Receiving $name"; engine.statusChanged()
        val tmp = engine.tempFile()
        try {
            tmp.outputStream().buffered(256 * 1024).use { cam.getObject(handle, it) }
            engine.ingest(tmp, name)
        } catch (e: PtpCamera.PtpException) {
            tmp.delete(); engine.error("Camera refused to send $name (code 0x${e.code.toString(16)})")
        } catch (e: Exception) {
            tmp.delete(); throw e
        } finally {
            if (engine.processing == "Receiving $name") { engine.processing = null; engine.statusChanged() }
        }
    }

    private fun isPhoto(info: PtpCamera.ObjectInfo): Boolean {
        if (info.format == PtpCamera.FORMAT_ASSOCIATION) return false
        if (info.format == PtpCamera.FORMAT_EXIF_JPEG || info.format == PtpCamera.FORMAT_JFIF) return true
        return info.filename.substringAfterLast('.', "").lowercase() in Engine.PHOTO_EXT
    }

    /** Generic: remember what is on the card now, then import every new photo that appears. */
    private fun poll(cam: PtpCamera, model: String) {
        val known = HashSet<Int>()
        cam.objectHandles().forEach { known += it }
        status("📷 $model connected over USB — ready")
        while (running) {
            Thread.sleep(1000)
            val now = cam.objectHandles()
            for (h in now) {
                if (!known.add(h)) continue
                val info = cam.objectInfo(h) ?: continue
                if (isPhoto(info)) download(cam, h, info)
            }
        }
    }

    /** Sony "PC Remote": photos taken are pushed to the host as object 0xFFFFC001. */
    private fun sonyRemote(cam: PtpCamera, model: String): Boolean {
        val ok = runCatching {
            fun sdio(p: Int) = cam.command(0x9201, intArrayOf(p, 0, 0), collect = true)
            if (sdio(1).code != PtpCamera.RC_OK) return@runCatching false
            sdio(2)
            val v = cam.command(0x9202, intArrayOf(0xC8), collect = true)
            if (v.code != PtpCamera.RC_OK) cam.command(0x9202, intArrayOf(0x12C), collect = true)
            sdio(3)
            true
        }.getOrDefault(false)
        if (!ok) return false
        status("📷 $model connected (Sony PC Remote) — ready")
        val recent = ArrayDeque<String>()
        while (running) {
            Thread.sleep(400)
            val info = cam.objectInfo(SONY_SHOT_HANDLE) ?: continue
            if (info.size <= 0 || !isPhoto(info)) continue
            val key = "${info.filename}:${info.size}"
            if (key in recent) continue
            recent.addLast(key); if (recent.size > 50) recent.removeFirst()
            download(cam, SONY_SHOT_HANDLE, info)
        }
        return true
    }

    /** Canon EOS: remote mode + event polling; each new file arrives as an ObjectAddedEx event. */
    private fun canonEvents(cam: PtpCamera, model: String): Boolean {
        val ok = runCatching {
            cam.command(0x9114, intArrayOf(1)).code == PtpCamera.RC_OK &&   // SetRemoteMode
                cam.command(0x9115, intArrayOf(1)).code == PtpCamera.RC_OK  // SetEventMode
        }.getOrDefault(false)
        if (!ok) return false
        cam.command(0x9116, intArrayOf(), collect = true) // drain the initial state dump
        status("📷 $model connected (Canon EOS) — ready")
        while (running) {
            Thread.sleep(500)
            val r = cam.command(0x9116, intArrayOf(), collect = true)
            val data = r.data ?: continue
            val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            val added = mutableListOf<Int>()
            while (b.remaining() >= 8) {
                val start = b.position()
                val size = b.int
                val type = b.int
                if (size < 8 || type == 0) break
                if ((type == 0xC181 || type == 0xC1A7) && size >= 12) added += b.int
                b.position((start + size).coerceAtMost(data.size))
            }
            for (h in added) {
                val info = cam.objectInfo(h) ?: continue
                if (isPhoto(info)) download(cam, h, info)
            }
        }
        return true
    }

    companion object {
        const val ACTION_PERMISSION = "com.instantshare.app.USB_PERMISSION"
        const val VENDOR_SONY = 0x054C
        const val VENDOR_CANON = 0x04A9
        const val SONY_SHOT_HANDLE = 0xFFFFC001.toInt()
    }
}
