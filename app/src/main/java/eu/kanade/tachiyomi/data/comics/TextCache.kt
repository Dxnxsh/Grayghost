package eu.kanade.tachiyomi.data.comics

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** There is no recent answer, and none may be asked for */
class NotKeptException : IOException("This was not looked up yet")

/** Keeps answers of catalogues, so that they are asked only once. */
class TextCache(
    private val folder: File,
    /** Gives only answers that were kept, and fails with [NotKeptException] when there is none */
    private val isKeptOnly: Boolean = false,
) {
    suspend fun get(
        key: String,
        maxAgeMs: Long,
        load: suspend () -> String,
    ): String {
        val name =
            MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(folder, name)
        if (file.exists() && System.currentTimeMillis() - file.lastModified() < maxAgeMs) return file.readText()
        if (isKeptOnly) throw NotKeptException()
        return load().also {
            folder.mkdirs()
            file.writeText(it)
        }
    }

    companion object {
        const val DAY_MS = 24 * 60 * 60 * 1000L
        const val MONTH_MS = 30 * DAY_MS
    }
}
