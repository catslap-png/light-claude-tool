package com.personal.audiobooks

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.audio.DefaultLightAudio
import com.thelightphone.sdk.audio.LightAudio
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ShelfItem(val book: Book, val detail: String)

class LibraryViewModel internal constructor(
    private val audio: LightAudio,
    private val library: LocalLibrary,
    private val settings: Settings,
) : LightViewModel<Unit>() {

    private val _items = MutableStateFlow<List<ShelfItem>>(emptyList())
    internal val items: StateFlow<List<ShelfItem>> = _items

    private val _loaded = MutableStateFlow(false)
    val loaded: StateFlow<Boolean> = _loaded

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        BookPlayer.connect(audio, library, settings)
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val playingId = BookPlayer.book.value?.id
            _items.value = withContext(Dispatchers.IO) {
                val lastId = library.lastBookId()
                library.list().map { book ->
                    val detail = if (book.id == playingId) {
                        "In the player · " + progressText(book, BookPlayer.currentSpot()?.let {
                            Progress(it.file, it.positionMs)
                        } ?: library.progress(book.id))
                    } else {
                        progressText(book, library.progress(book.id))
                    }
                    ShelfItem(book, detail)
                }.sortedByDescending { it.book.id == lastId }
            }
            _loaded.value = true
        }
    }

}

internal fun progressText(book: Book, progress: Progress): String {
    if (progress.finished) return "Finished"
    if (progress.savedAt == 0L && progress.file == 0 && progress.positionMs == 0L) {
        val length = if (book.durationMs > 0) BookMath.hoursMinutes(book.durationMs) else "${book.chapters.size} chapters"
        return "Not started · $length"
    }
    val spot = Spot(progress.file, progress.positionMs)
    val chapter = BookMath.chapterIndexAt(book.chapters, spot) + 1
    val durations = book.files.map { it.durationMs }
    val total = book.durationMs
    val chapterText = "Chapter $chapter of ${book.chapters.size}"
    if (total <= 0 || durations.any { it <= 0 }) return chapterText
    val elapsed = BookMath.elapsedInBook(durations, spot)
    val percent = (elapsed * 100 / total).coerceIn(0, 100)
    return "$chapterText · $percent% · ${BookMath.hoursMinutes(total - elapsed)} left"
}

@InitialScreen
class LibraryScreen(private val sealedActivity: SealedLightActivity) :
    LightScreen<Unit, LibraryViewModel>(sealedActivity) {

    override val viewModelClass: Class<LibraryViewModel>
        get() = LibraryViewModel::class.java

    override fun createViewModel() = LibraryViewModel(
        audio = DefaultLightAudio(sealedActivity),
        library = LocalLibrary(lightContext.filesDir),
        settings = Settings(lightContext.dataStore),
    )

    private fun openBook(bookId: String) {
        navigateTo<Unit>(screenFactory = { PlayerScreen(it, bookId) })
    }

    private fun openGetBooks() {
        navigateTo<Unit>(screenFactory = { GetBooksScreen(it) })
    }

    private fun openSettings() {
        navigateTo<Unit>(screenFactory = { SettingsScreen(it) })
    }

    @Composable
    override fun Content() {
        val items by viewModel.items.collectAsState()
        val loaded by viewModel.loaded.collectAsState()
        val finishedDownloads by Downloads.finished.collectAsState()

        // a download that finishes while this screen shows appears straight away
        LaunchedEffect(finishedDownloads) { viewModel.refresh() }

        Page {
            LightTopBar(
                center = LightTopBarCenter.Text("Audiobooks"),
                rightButton = LightBarButton.LightIcon(
                    icon = LightIcons.SETTINGS,
                    onClick = ::openSettings,
                    contentDescription = "Settings",
                ),
            )
            LightScrollView(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 1f.gridUnitsAsDp()),
            ) {
                if (loaded && items.isEmpty()) {
                    Hint("No books on the phone yet. Tap GET BOOKS to download one from your server.")
                }
                items.forEach { item ->
                    ListRow(
                        title = item.book.title,
                        detail = item.detail,
                        onClick = { openBook(item.book.id) },
                    )
                }
            }
            LightBottomBar(
                items = listOf(
                    LightBarButton.Text(text = "GET BOOKS", onClick = ::openGetBooks),
                ),
            )
        }
    }
}
