package com.instantshare.app

import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.io.FileInputStream

/** Serves the guest pages from the phone itself. Guests reach it over the phone's hotspot / Wi-Fi. */
class WebServer(private val engine: Engine, port: Int) : NanoHTTPD(port) {
    private val photoTpl by lazy { asset("photo.html") }
    private val galleryTpl by lazy { asset("gallery.html") }

    private fun asset(name: String) = engine.ctx.assets.open(name).bufferedReader().use { it.readText() }

    override fun serve(session: IHTTPSession): Response {
        val parts = session.uri.trim('/').split('/')
        return try {
            when (parts.getOrNull(0)) {
                "", null, "e" -> gallery(parts.getOrNull(1) ?: engine.settings.eventSlug())
                "p" -> photoPage(parts.getOrNull(1))
                "d" -> image(parts.getOrNull(1), edited = true, download = true)
                "img" -> image(parts.getOrNull(1)?.removeSuffix(".jpg"), edited = true, download = false)
                "thumb" -> image(parts.getOrNull(1)?.removeSuffix(".jpg"), edited = false, download = false)
                else -> notFound()
            }
        } catch (t: Throwable) {
            newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Error")
        }
    }

    private fun notFound() = newFixedLengthResponse(Response.Status.NOT_FOUND, "text/html; charset=utf-8",
        "<p style='font-family:sans-serif;text-align:center;margin-top:40px'>Photo not found</p>")

    private fun html(s: String) = newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", s)

    private fun photoPage(id: String?): Response {
        val p = id?.let { engine.store.get(it) } ?: return notFound()
        return html(photoTpl
            .replace("{{EVENT}}", esc(p.eventName))
            .replace("{{IMG}}", "/img/${p.id}.jpg?v=${p.version}")
            .replace("{{DOWNLOAD}}", "/d/${p.id}")
            .replace("{{SHARE_URL}}", esc(engine.photoUrl(p)))
            .replace("{{GALLERY}}", "/e/${p.event}")
            .replace("{{FILENAME}}", "${p.event}-${p.id}.jpg"))
    }

    private fun gallery(slug: String): Response {
        val photos = engine.store.forEvent(slug)
        val name = photos.firstOrNull()?.eventName ?: if (slug == engine.settings.eventSlug()) engine.settings.eventName else slug
        val items = photos.joinToString("\n") {
            "<a href=\"/p/${it.id}\"><img loading=\"lazy\" src=\"/thumb/${it.id}.jpg?v=${it.version}\" alt=\"\"></a>"
        }.ifEmpty { "<p class=\"empty\">No photos yet.</p>" }
        return html(galleryTpl.replace("{{EVENT}}", esc(name)).replace("{{ITEMS}}", items))
    }

    private fun image(id: String?, edited: Boolean, download: Boolean): Response {
        val p = id?.let { engine.store.get(it) } ?: return notFound()
        val f: File = if (edited) engine.store.editedFile(p) else engine.store.thumbFile(p)
        if (!f.exists()) return notFound()
        val r = newFixedLengthResponse(Response.Status.OK, "image/jpeg", FileInputStream(f), f.length())
        r.addHeader("Cache-Control", "public, max-age=300")
        if (download) r.addHeader("Content-Disposition", "attachment; filename=\"${p.event}-${p.id}.jpg\"")
        return r
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")
}
