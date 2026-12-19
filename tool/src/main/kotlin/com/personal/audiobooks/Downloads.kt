package com.personal.audiobooks

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal sealed interface DownloadState {
    data class Running(val bytes: Long, val total: Long) : DownloadState
    data class Failed(val message: String) : DownloadState
}

/**
 * Downloads books in the background of the tool, one at a time, so they keep
 * going when you leave the "Get books" screen.
 */
internal object Downloads {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val states: StateFlow<Map<String, DownloadState>> = _states

    private val _finished = MutableStateFlow(0)
    /** Goes up by one each time a book finishes, so screens can refresh. */
    val finished: StateFlow<Int> = _finished

    private val lock = Any()

    fun start(book: Book, library: LocalLibrary, settings: Settings) {
        synchronized(lock) {
            if (_states.value[book.id] is DownloadState.Running) return
            _states.update { it + (book.id to DownloadState.Running(0, book.totalBytes)) }
        }
        scope.launch {
            val result = runCatching {
                val url = settings.serverUrl()
                val key = settings.serverKey()
                var doneBefore = 0L
                book.files.forEachIndexed { index, file ->
                    ServerClient.downloadFile(
                        url = url,
                        key = key,
                        bookId = book.id,
                        index = index,
                        target = library.audioFile(book, index),
                        expectedBytes = file.bytes,
                        onProgress = { bytes ->
                            _states.update {
                                it + (book.id to DownloadState.Running(doneBefore + bytes, book.totalBytes))
                            }
                        },
                    )
                    doneBefore += file.bytes
                }
                library.markComplete(book)
            }
            result.onSuccess {
                _states.update { it - book.id }
                _finished.update { it + 1 }
            }.onFailure { e ->
                _states.update {
                    it + (book.id to DownloadState.Failed(e.message ?: "Download failed."))
                }
            }
        }
    }

    fun clearFailure(bookId: String) {
        _states.update { if (it[bookId] is DownloadState.Failed) it - bookId else it }
    }
}
