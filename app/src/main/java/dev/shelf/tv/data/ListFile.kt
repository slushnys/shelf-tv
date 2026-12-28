package dev.shelf.tv.data

import android.util.Log
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import java.io.File
import java.io.FileOutputStream

/** A short list in a JSON file of its own ([name] in [dir]), no file for an empty one. Call it off the main thread, one call at a time. */
class ListFile<T>(dir: File, private val name: String, private val entry: KSerializer<T>) {
    private val file = File(dir, name)
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    /** What was kept. An entry that cannot be read (an older or a broken file) is left out, the others stay. */
    fun load(): List<T> = runCatching {
        if (!file.exists()) return emptyList()
        (json.parseToJsonElement(file.readText()) as JsonArray).mapNotNull { e -> runCatching { json.decodeFromJsonElement(entry, e) }.getOrNull() }
    }.onFailure { Log.w("Shelf", "$name read: ${it.javaClass.simpleName}") }.getOrNull().orEmpty()

    /** On the disk when it returns, not only on its way there: the TV may lose its power the next moment. */
    fun save(list: List<T>) {
        runCatching {
            if (list.isEmpty()) { file.delete(); return }
            val tmp = File(file.parentFile, "$name.tmp")
            FileOutputStream(tmp).use { out ->
                out.write(json.encodeToString(ListSerializer(entry), list).toByteArray())
                out.fd.sync()
            }
            tmp.renameTo(file)
        }.onFailure { Log.w("Shelf", "$name write: ${it.javaClass.simpleName}") }
    }
}
