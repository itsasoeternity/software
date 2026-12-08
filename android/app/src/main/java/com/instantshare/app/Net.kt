package com.instantshare.app

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.net.Inet4Address
import java.net.NetworkInterface

object Net {
    /**
     * The phone's address on the local network. Prefers the phone's own hotspot,
     * then Wi-Fi, and never the mobile-data interface.
     */
    fun localIp(): String? {
        val candidates = mutableListOf<Pair<Int, String>>()
        runCatching {
            for (nif in NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                val n = nif.name.lowercase()
                if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("tun") || n.startsWith("dummy")) continue
                for (addr in nif.inetAddresses) {
                    if (addr !is Inet4Address || addr.isLoopbackAddress || addr.isLinkLocalAddress) continue
                    val prio = when {
                        n.startsWith("ap") || n.startsWith("swlan") || n.contains("softap") -> 0
                        n.startsWith("wlan") -> 1
                        n.startsWith("eth") || n.startsWith("rndis") || n.startsWith("usb") -> 2
                        else -> 3
                    }
                    candidates += prio to addr.hostAddress!!
                }
            }
        }
        return candidates.minByOrNull { it.first }?.second
    }

    fun qr(text: String, size: Int = 720): Bitmap {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 2))
        val px = IntArray(size * size)
        for (y in 0 until size) for (x in 0 until size) px[y * size + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }
}
