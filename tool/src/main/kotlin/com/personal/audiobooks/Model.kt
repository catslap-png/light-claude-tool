package com.personal.audiobooks

import kotlinx.serialization.Serializable

/** One audio file of a book, as the book server describes it. */
@Serializable
internal data class BookFile(
    val name: String,
    val bytes: Long,
    val durationMs: Long = 0,
)

/** A chapter starts at [startMs] inside the book's file number [file]. */
@Serializable
internal data class Chapter(
    val title: String,
    val file: Int,
    val startMs: Long,
)

/** A book: one file with chapters inside, or one file per chapter. */
@Serializable
internal data class Book(
    val id: String,
    val title: String,
    val author: String = "",
    val files: List<BookFile>,
    val chapters: List<Chapter>,
    val totalBytes: Long = 0,
    val durationMs: Long = 0,
)

@Serializable
internal data class BookList(val books: List<Book> = emptyList())

/** Where the listener is in a book. Saved on the phone. */
@Serializable
internal data class Progress(
    val file: Int = 0,
    val positionMs: Long = 0,
    val finished: Boolean = false,
    val savedAt: Long = 0,
)
