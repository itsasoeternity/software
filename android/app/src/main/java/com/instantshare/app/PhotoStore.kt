package com.instantshare.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Photo(
    val id: String,
    val event: String,
    val eventName: String,
    val name: String,
    val original: String,
    val createdAt: Long,
    var preset: String,
    var version: Int = 1,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("event", event).put("eventName", eventName)
        .put("name", name).put("original", original).put("createdAt", createdAt)
        .put("preset", preset).put("version", version)

    companion object {
        fun fromJson(o: JSONObject) = Photo(
            o.getString("id"), o.getString("event"), o.getString("eventName"), o.getString("name"),
            o.getString("original"), o.getLong("createdAt"), o.optString("preset"), o.optInt("version", 1),
        )
    }
}

/** Photo list (newest first) kept in a JSON file; images live under files/events/<slug>/. */
class PhotoStore(ctx: Context) {
    private val root = File(ctx.filesDir, "events").apply { mkdirs() }
    private val index = File(ctx.filesDir, "photos.json")
    private val photos = mutableListOf<Photo>()

    init {
        if (index.exists()) runCatching {
            val arr = JSONArray(index.readText())
            for (i in 0 until arr.length()) photos += Photo.fromJson(arr.getJSONObject(i))
        }
    }

    @Synchronized private fun save() {
        val arr = JSONArray().apply { photos.forEach { put(it.toJson()) } }
        val tmp = File(index.path + ".tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(index)
    }

    fun dir(event: String, kind: String) = File(File(root, event), kind).apply { mkdirs() }
    fun originalFile(p: Photo) = File(dir(p.event, "originals"), p.original)
    fun editedFile(p: Photo) = File(dir(p.event, "edited"), "${p.id}.jpg")
    fun thumbFile(p: Photo) = File(dir(p.event, "thumbs"), "${p.id}.jpg")

    @Synchronized fun add(p: Photo) { photos.add(0, p); save() }
    @Synchronized fun get(id: String) = photos.find { it.id == id }
    @Synchronized fun forEvent(event: String) = photos.filter { it.event == event }
    @Synchronized fun update(p: Photo) { save() }
    @Synchronized fun remove(p: Photo) {
        photos.remove(p); save()
        originalFile(p).delete(); editedFile(p).delete(); thumbFile(p).delete()
    }
}
