package com.personal.audiobooks

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json

internal val json = Json { ignoreUnknownKeys = true }

/** Server address, key and playback speed, kept in the tool's private storage. */
internal class Settings(private val dataStore: DataStore<Preferences>) {
    private object Keys {
        val SERVER_URL = stringPreferencesKey("server_url")
        val SERVER_KEY = stringPreferencesKey("server_key")
        val SPEED = floatPreferencesKey("speed")
    }

    suspend fun serverUrl(): String = dataStore.data.first()[Keys.SERVER_URL].orEmpty()
    suspend fun serverKey(): String = dataStore.data.first()[Keys.SERVER_KEY].orEmpty()
    suspend fun speed(): Float = dataStore.data.first()[Keys.SPEED] ?: 1.0f

    suspend fun setServerUrl(value: String) = dataStore.edit { it[Keys.SERVER_URL] = value.trim() }
    suspend fun setServerKey(value: String) = dataStore.edit { it[Keys.SERVER_KEY] = value.trim() }
    suspend fun setSpeed(value: Float) = dataStore.edit { it[Keys.SPEED] = value }
}

/**
 * Books downloaded to the phone. Each book has its own folder in the tool's
 * private storage: book.json (chapters etc.), the audio files named 0.mp3,
 * 1.mp3, ..., and progress.json (where you are).
 */
internal class LocalLibrary(filesDir: File) {
    private val root = File(filesDir, "books")
    private val lastBookFile = File(root, "last-book.txt")

    fun list(): List<Book> =
        root.listFiles { file -> file.isDirectory }
            .orEmpty()
            .mapNotNull { readBook(it.name) }
            .sortedBy { it.title.lowercase() }

    fun readBook(id: String): Book? {
        if (!isSafeId(id)) return null
        val file = File(bookDir(id), "book.json")
        if (!file.isFile) return null
        return runCatching { json.decodeFromString(Book.serializer(), file.readText()) }.getOrNull()
    }

    fun has(id: String): Boolean = readBook(id) != null

    fun bookDir(id: String): File {
        require(isSafeId(id)) { "Bad book id" }
        return File(root, id)
    }

    fun audioFile(book: Book, index: Int): File {
        val name = book.files.getOrNull(index)?.name.orEmpty()
        val ext = name.substringAfterLast('.', "").lowercase().filter { it.isLetterOrDigit() }.take(5)
        return File(bookDir(book.id), "$index.${ext.ifEmpty { "audio" }}")
    }

    /** Called once every file is downloaded; the book then shows in the library. */
    fun markComplete(book: Book) {
        writeAtomically(File(bookDir(book.id), "book.json"), json.encodeToString(Book.serializer(), book))
    }

    fun progress(id: String): Progress {
        if (!isSafeId(id)) return Progress()
        val file = File(bookDir(id), "progress.json")
        if (!file.isFile) return Progress()
        return runCatching { json.decodeFromString(Progress.serializer(), file.readText()) }
            .getOrDefault(Progress())
    }

    fun saveProgress(id: String, progress: Progress) {
        val dir = bookDir(id)
        if (!dir.isDirectory) return // the book was deleted
        writeAtomically(File(dir, "progress.json"), json.encodeToString(Progress.serializer(), progress))
    }

    fun lastBookId(): String? =
        runCatching { lastBookFile.readText().trim() }.getOrNull()?.takeIf { isSafeId(it) && has(it) }

    fun setLastBookId(id: String) {
        root.mkdirs()
        writeAtomically(lastBookFile, id)
    }

    fun delete(id: String) {
        if (!isSafeId(id)) return
        bookDir(id).deleteRecursively()
    }

    private fun writeAtomically(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }

    companion object {
        private val SAFE_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
        fun isSafeId(id: String) = SAFE_ID.matches(id)
    }
}
