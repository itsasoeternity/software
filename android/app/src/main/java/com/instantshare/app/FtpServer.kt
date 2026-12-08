package com.instantshare.app

import android.util.Log
import java.io.*
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * A small upload-only FTP server for cameras with "FTP transfer" (Sony, Canon, Nikon, Fujifilm...).
 * Every file the camera uploads is handed to the engine and edited. Nothing can be downloaded.
 */
class FtpServer(
    private val engine: Engine,
    private val port: Int,
    private val user: String,
    private val pass: String,
) {
    private var server: ServerSocket? = null
    private val pool = Executors.newCachedThreadPool()

    fun start() {
        val s = ServerSocket()
        s.reuseAddress = true
        s.bind(InetSocketAddress(port))
        server = s
        pool.execute {
            while (!s.isClosed) {
                val client = runCatching { s.accept() }.getOrNull() ?: break
                pool.execute { Session(client).run() }
            }
        }
    }

    fun stop() {
        runCatching { server?.close() }
        pool.shutdownNow()
    }

    private inner class Session(private val ctrl: Socket) {
        private val out = BufferedWriter(OutputStreamWriter(ctrl.getOutputStream(), Charsets.UTF_8))
        private val inp = BufferedReader(InputStreamReader(ctrl.getInputStream(), Charsets.UTF_8))
        private var userOk = false
        private var loggedIn = false
        private var pasv: ServerSocket? = null
        private var activeAddr: InetSocketAddress? = null
        private var cwd = "/"
        private var renameFrom: String? = null
        /** Files uploaded under a temporary name (some cameras rename after upload). */
        private val held = mutableMapOf<String, File>()

        private fun reply(s: String) { out.write(s + "\r\n"); out.flush() }

        fun run() {
            try {
                ctrl.soTimeout = 10 * 60 * 1000
                reply("220 Instant Share ready")
                while (true) {
                    val line = inp.readLine() ?: break
                    val cmd = line.substringBefore(' ').uppercase()
                    val arg = if (line.contains(' ')) line.substringAfter(' ') else ""
                    if (!loggedIn && cmd !in setOf("USER", "PASS", "QUIT", "FEAT", "SYST", "AUTH", "OPTS")) {
                        reply("530 Please log in"); continue
                    }
                    if (!handle(cmd, arg)) break
                }
            } catch (e: IOException) {
                Log.d(Engine.TAG, "FTP session ended: ${e.message}")
            } finally {
                held.values.forEach { it.delete() }
                runCatching { pasv?.close() }
                runCatching { ctrl.close() }
            }
        }

        private fun handle(cmd: String, arg: String): Boolean {
            when (cmd) {
                "USER" -> { userOk = arg == user; reply("331 Password required") }
                "PASS" -> if (userOk && arg == pass) {
                    loggedIn = true; reply("230 Logged in")
                    engine.cameraStatus = "Camera connected over Wi-Fi (FTP)"; engine.statusChanged()
                } else reply("530 Login incorrect")
                "AUTH" -> reply("502 TLS not supported")
                "SYST" -> reply("215 UNIX Type: L8")
                "FEAT" -> { reply("211-Features:"); reply(" PASV"); reply(" EPSV"); reply(" UTF8"); reply(" SIZE"); reply("211 End") }
                "OPTS" -> reply("200 OK")
                "NOOP", "MODE", "STRU", "TYPE", "ALLO" -> reply("200 OK")
                "PWD", "XPWD" -> reply("257 \"$cwd\"")
                "CWD", "XCWD" -> { cwd = resolve(arg); reply("250 OK") }
                "CDUP" -> { cwd = resolve(".."); reply("250 OK") }
                "MKD", "XMKD" -> reply("257 \"${resolve(arg)}\" created")
                "RMD", "DELE" -> reply("250 OK")
                "SIZE", "MDTM" -> reply("550 No such file")
                "REST" -> reply("350 OK")
                "PASV" -> openPasv(extended = false)
                "EPSV" -> openPasv(extended = true)
                "PORT" -> {
                    val n = arg.split(',').map { it.trim().toInt() }
                    activeAddr = InetSocketAddress("${n[0]}.${n[1]}.${n[2]}.${n[3]}", n[4] * 256 + n[5])
                    reply("200 PORT OK")
                }
                "LIST", "NLST", "MLSD" -> {
                    reply("150 Listing")
                    dataSocket()?.close()
                    reply("226 Done")
                }
                "STOR", "APPE", "STOU" -> store(arg.ifEmpty { "upload.jpg" })
                "RNFR" -> { renameFrom = arg.substringAfterLast('/'); reply("350 Ready for RNTO") }
                "RNTO" -> {
                    val from = renameFrom?.let { held.remove(it) }
                    val to = arg.substringAfterLast('/')
                    renameFrom = null
                    reply("250 Renamed")
                    if (from != null) accept(from, to)
                }
                "QUIT" -> { reply("221 Bye"); return false }
                else -> reply("502 Not implemented")
            }
            return true
        }

        private fun resolve(p: String): String = when {
            p.startsWith("/") -> p
            p == ".." -> cwd.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" }
            else -> cwd.trimEnd('/') + "/" + p
        }

        private fun openPasv(extended: Boolean) {
            runCatching { pasv?.close() }
            val s = ServerSocket(0)
            s.soTimeout = 30_000
            pasv = s
            activeAddr = null
            val p = s.localPort
            if (extended) reply("229 Entering Extended Passive Mode (|||$p|)")
            else {
                val ip = (ctrl.localAddress as? java.net.Inet4Address ?: InetAddress.getByName(Net.localIp() ?: "127.0.0.1"))
                    .hostAddress!!.replace('.', ',')
                reply("227 Entering Passive Mode ($ip,${p / 256},${p % 256})")
            }
        }

        private fun dataSocket(): Socket? {
            pasv?.let { s -> return try { s.accept() } finally { s.close(); pasv = null } }
            activeAddr?.let { return Socket().apply { connect(it, 15_000) } }
            reply("425 Use PASV first")
            return null
        }

        private fun store(path: String) {
            val name = path.substringAfterLast('/')
            reply("150 Ready to receive $name")
            val sock = dataSocket() ?: return
            val tmp = engine.tempFile()
            try {
                sock.getInputStream().use { input -> tmp.outputStream().use { input.copyTo(it, 256 * 1024) } }
            } catch (e: IOException) {
                tmp.delete(); reply("426 Transfer failed"); return
            } finally {
                runCatching { sock.close() }
            }
            reply("226 Transfer complete")
            accept(tmp, name)
        }

        private fun accept(file: File, name: String) {
            val ext = name.substringAfterLast('.', "").lowercase()
            if (ext in Engine.PHOTO_EXT) engine.ingest(file, name)
            else if (ext in setOf("tmp", "part", "")) held[name] = file   // wait for RNTO
            else file.delete()                                             // RAW, video, etc.
        }
    }
}
