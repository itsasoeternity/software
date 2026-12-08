package com.instantshare.app

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal PTP (Picture Transfer Protocol, ISO 15740) client over Android's USB host API.
 * Only what is needed to notice new photos and download them.
 */
class PtpCamera(private val conn: UsbDeviceConnection, intf: UsbInterface) {
    private val epIn: UsbEndpoint
    private val epOut: UsbEndpoint
    private var txId = 0

    class PtpException(val code: Int, msg: String) : IOException(msg)

    class ObjectInfo(val format: Int, val size: Long, val filename: String)

    init {
        var i: UsbEndpoint? = null
        var o: UsbEndpoint? = null
        for (n in 0 until intf.endpointCount) {
            val ep = intf.getEndpoint(n)
            if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (ep.direction == UsbConstants.USB_DIR_IN) i = ep else o = ep
        }
        epIn = i ?: throw IOException("Camera has no bulk-in endpoint")
        epOut = o ?: throw IOException("Camera has no bulk-out endpoint")
    }

    // ------------------------------------------------------------ operations
    fun openSession() {
        txId = 0
        val r = command(OP_OPEN_SESSION, intArrayOf(1))
        if (r.code != RC_OK && r.code != RC_SESSION_ALREADY_OPEN) throw PtpException(r.code, "OpenSession failed")
    }

    fun closeSession() = runCatching { command(OP_CLOSE_SESSION, intArrayOf()) }

    fun deviceInfoModel(): String = runCatching {
        val data = command(OP_GET_DEVICE_INFO, intArrayOf(), collect = true).data ?: return ""
        val b = le(data)
        b.position(8) // StandardVersion u16, VendorExtensionID u32, VendorExtensionVersion u16
        readString(b) // VendorExtensionDesc
        b.short // FunctionalMode
        repeat(5) { skipArray16(b) } // operations, events, device props, capture formats, image formats
        readString(b) // Manufacturer
        readString(b) // Model
    }.getOrDefault("")

    fun objectHandles(): IntArray {
        var r = command(OP_GET_OBJECT_HANDLES, intArrayOf(-1, 0, 0), collect = true)
        if (r.code != RC_OK) r = command(OP_GET_OBJECT_HANDLES, intArrayOf(-1), collect = true)
        if (r.code != RC_OK) throw PtpException(r.code, "GetObjectHandles failed")
        val b = le(r.data ?: return IntArray(0))
        return IntArray(b.int) { b.int }
    }

    fun objectInfo(handle: Int): ObjectInfo? {
        val r = command(OP_GET_OBJECT_INFO, intArrayOf(handle), collect = true)
        if (r.code != RC_OK) return null
        val b = le(r.data ?: return null)
        b.int                       // StorageID
        val format = b.short.toInt() and 0xFFFF
        b.short                     // ProtectionStatus
        val size = b.int.toLong() and 0xFFFFFFFFL
        b.position(52)
        return ObjectInfo(format, size, readString(b))
    }

    /** Streams the object to [out]. */
    fun getObject(handle: Int, out: OutputStream) {
        val r = command(OP_GET_OBJECT, intArrayOf(handle), sink = out)
        if (r.code != RC_OK) throw PtpException(r.code, "GetObject failed")
    }

    /** Raw operation for vendor-specific commands. */
    fun command(code: Int, params: IntArray, collect: Boolean = false, sink: OutputStream? = null): Response {
        val id = ++txId
        // Command container
        val cmd = le(ByteArray(12 + 4 * params.size)).apply {
            putInt(12 + 4 * params.size); putShort(TYPE_COMMAND.toShort()); putShort(code.toShort()); putInt(id)
            params.forEach { putInt(it) }
        }.array()
        write(cmd)

        // Data phase (optional) then response
        val collected = if (collect) java.io.ByteArrayOutputStream() else null
        while (true) {
            val first = readPacket()
            val hdr = le(first)
            val length = hdr.int.toLong() and 0xFFFFFFFFL
            val type = hdr.short.toInt()
            val rcode = hdr.short.toInt() and 0xFFFF
            hdr.int // transaction id
            when (type) {
                TYPE_DATA -> {
                    var remaining = length - first.size
                    val target = sink ?: collected
                    target?.write(first, 12, first.size - 12)
                    while (remaining > 0) {
                        val chunk = readPacket()
                        target?.write(chunk)
                        remaining -= chunk.size
                    }
                }
                TYPE_RESPONSE -> {
                    val ps = IntArray(((length - 12) / 4).toInt().coerceIn(0, 5)) { hdr.int }
                    return Response(rcode, ps, collected?.toByteArray())
                }
                else -> throw IOException("Unexpected PTP container type $type")
            }
        }
    }

    class Response(val code: Int, val params: IntArray, val data: ByteArray?)

    // ------------------------------------------------------------ USB I/O
    private val buf = ByteArray(512 * 1024)

    private fun write(data: ByteArray) {
        val n = conn.bulkTransfer(epOut, data, data.size, TIMEOUT)
        if (n != data.size) throw IOException("USB write failed ($n)")
    }

    /** Reads one bulk transfer, skipping zero-length packets. */
    private fun readPacket(): ByteArray {
        repeat(20) {
            val n = conn.bulkTransfer(epIn, buf, buf.size, TIMEOUT)
            if (n < 0) throw IOException("USB read failed — camera disconnected or busy")
            if (n > 0) return buf.copyOf(n)
        }
        throw IOException("Camera did not answer")
    }

    private fun le(a: ByteArray): ByteBuffer = ByteBuffer.wrap(a).order(ByteOrder.LITTLE_ENDIAN)

    private fun readString(b: ByteBuffer): String {
        if (!b.hasRemaining()) return ""
        val n = b.get().toInt() and 0xFF
        if (n == 0) return ""
        val sb = StringBuilder()
        for (i in 0 until n) {
            if (b.remaining() < 2) break
            val c = b.short.toInt().toChar()
            if (c != '\u0000') sb.append(c)
        }
        return sb.toString()
    }

    private fun skipArray16(b: ByteBuffer) { val n = b.int; b.position(b.position() + 2 * n) }

    companion object {
        const val TIMEOUT = 5000
        const val TYPE_COMMAND = 1
        const val TYPE_DATA = 2
        const val TYPE_RESPONSE = 3

        const val OP_GET_DEVICE_INFO = 0x1001
        const val OP_OPEN_SESSION = 0x1002
        const val OP_CLOSE_SESSION = 0x1003
        const val OP_GET_OBJECT_HANDLES = 0x1007
        const val OP_GET_OBJECT_INFO = 0x1008
        const val OP_GET_OBJECT = 0x1009

        const val RC_OK = 0x2001
        const val RC_SESSION_ALREADY_OPEN = 0x201E

        const val FORMAT_ASSOCIATION = 0x3001
        const val FORMAT_EXIF_JPEG = 0x3801
        const val FORMAT_JFIF = 0x3808
    }
}
