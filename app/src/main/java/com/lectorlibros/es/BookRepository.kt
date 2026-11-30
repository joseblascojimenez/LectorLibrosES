package com.lectorlibros.es

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class BookRepository(context: Context) {

    private val appContext = context.applicationContext
    private val booksDir = File(appContext.filesDir, "books").apply { mkdirs() }
    private val metaFile = File(appContext.filesDir, "library.json")
    private val prefs = appContext.getSharedPreferences("lector_prefs", Context.MODE_PRIVATE)

    fun saveBook(title: String, format: String, sentences: List<String>): BookMeta {
        val id = UUID.randomUUID().toString()
        val bookFile = File(booksDir, "$id.txt")
        bookFile.writeText(sentences.joinToString("
"), Charsets.UTF_8)

        val meta = BookMeta(
            id = id,
            title = title,
            format = format,
            totalSentences = sentences.size,
            currentIndex = 0,
            lastOpened = System.currentTimeMillis()
        )

        val all = getAllBooks().toMutableList()
        all.add(0, meta)
        saveLibraryMeta(all)
        setLastBookId(id)
        return meta
    }

    fun getAllBooks(): List<BookMeta> {
        if (!metaFile.exists()) return emptyList()
        return try {
            val arr = JSONArray(metaFile.readText(Charsets.UTF_8))
            val list = mutableListOf<BookMeta>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    BookMeta(
                        id = obj.getString("id"),
                        title = obj.getString("title"),
                        format = obj.optString("format", "TXT"),
                        totalSentences = obj.optInt("totalSentences", 0),
                        currentIndex = obj.optInt("currentIndex", 0),
                        lastOpened = obj.optLong("lastOpened", 0L)
                    )
                )
            }
            list.sortedByDescending { it.lastOpened }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun getBookMeta(bookId: String): BookMeta? {
        return getAllBooks().firstOrNull { it.id == bookId }
    }

    fun loadSentences(bookId: String): List<String> {
        val file = File(booksDir, "$bookId.txt")
        if (!file.exists()) return emptyList()
        return file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }
    }

    fun updateProgress(bookId: String, currentIndex: Int) {
        val all = getAllBooks().toMutableList()
        val idx = all.indexOfFirst { it.id == bookId }
        if (idx >= 0) {
            all[idx].currentIndex = currentIndex
            all[idx].lastOpened = System.currentTimeMillis()
            saveLibraryMeta(all)
        }
    }

    fun deleteBook(bookId: String) {
        val file = File(booksDir, "$bookId.txt")
        if (file.exists()) file.delete()
        val remaining = getAllBooks().filterNot { it.id == bookId }
        saveLibraryMeta(remaining)
        if (getLastBookId() == bookId) {
            setLastBookId(remaining.firstOrNull()?.id)
        }
    }

    fun getLastBookId(): String? = prefs.getString("last_book_id", null)

    fun setLastBookId(bookId: String?) {
        prefs.edit().putString("last_book_id", bookId).apply()
    }

    fun getSavedSpeed(): Float = prefs.getFloat("speech_speed", 1.0f)

    fun saveSpeed(speed: Float) {
        prefs.edit().putFloat("speech_speed", speed).apply()
    }

    private fun saveLibraryMeta(list: List<BookMeta>) {
        val arr = JSONArray()
        for (book in list) {
            val obj = JSONObject().apply {
                put("id", book.id)
                put("title", book.title)
                put("format", book.format)
                put("totalSentences", book.totalSentences)
                put("currentIndex", book.currentIndex)
                put("lastOpened", book.lastOpened)
            }
            arr.put(obj)
        }
        metaFile.writeText(arr.toString(), Charsets.UTF_8)
    }
}
