package com.personal.audiobooks

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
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

internal sealed interface ServerList {
    data object Loading : ServerList
    data class Problem(val message: String) : ServerList
    data class Loaded(val books: List<Book>, val onPhone: Set<String>) : ServerList
}

class GetBooksViewModel internal constructor(
    private val library: LocalLibrary,
    private val settings: Settings,
) : LightViewModel<Unit>() {

    private val _list = MutableStateFlow<ServerList>(ServerList.Loading)
    internal val list: StateFlow<ServerList> = _list

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        load()
    }

    fun load() {
        _list.value = ServerList.Loading
        viewModelScope.launch {
            _list.value = withContext(Dispatchers.IO) {
                try {
                    val books = ServerClient.listBooks(settings.serverUrl(), settings.serverKey())
                    ServerList.Loaded(books, books.map { it.id }.filter { library.has(it) }.toSet())
                } catch (e: ServerException) {
                    ServerList.Problem(e.message ?: "Couldn't reach the server.")
                } catch (e: Exception) {
                    ServerList.Problem("Couldn't reach the server.")
                }
            }
        }
    }

    /** Marks books as on the phone once their download finishes. */
    fun refreshOnPhone() {
        val current = _list.value as? ServerList.Loaded ?: return
        viewModelScope.launch {
            val onPhone = withContext(Dispatchers.IO) {
                current.books.map { it.id }.filter { library.has(it) }.toSet()
            }
            val latest = _list.value as? ServerList.Loaded ?: return@launch
            _list.value = latest.copy(onPhone = onPhone)
        }
    }

    internal fun download(book: Book) {
        Downloads.clearFailure(book.id)
        Downloads.start(book, library, settings)
    }
}

class GetBooksScreen(sealedActivity: SealedLightActivity) :
    LightScreen<Unit, GetBooksViewModel>(sealedActivity) {

    override val viewModelClass: Class<GetBooksViewModel>
        get() = GetBooksViewModel::class.java

    override fun createViewModel() = GetBooksViewModel(
        library = LocalLibrary(lightContext.filesDir),
        settings = Settings(lightContext.dataStore),
    )

    @Composable
    override fun Content() {
        val list by viewModel.list.collectAsState()
        val downloads by Downloads.states.collectAsState()
        val finishedDownloads by Downloads.finished.collectAsState()

        LaunchedEffect(finishedDownloads) { viewModel.refreshOnPhone() }

        Page {
            LightTopBar(
                leftButton = LightBarButton.LightIcon(
                    icon = LightIcons.BACK,
                    onClick = { goBack() },
                    contentDescription = "Back",
                ),
                center = LightTopBarCenter.Text("Get books"),
            )
            LightScrollView(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 1f.gridUnitsAsDp()),
            ) {
                when (val state = list) {
                    ServerList.Loading -> Hint("Asking your server…")
                    is ServerList.Problem -> Hint(state.message)
                    is ServerList.Loaded -> {
                        if (state.books.isEmpty()) {
                            Hint("Your server has no books yet. Upload some from a computer: open your server's address in a web browser.")
                        }
                        state.books.forEach { book ->
                            val onPhone = book.id in state.onPhone
                            val download = downloads[book.id]
                            val detail = when {
                                onPhone -> "On the phone"
                                download is DownloadState.Running -> {
                                    val percent = if (download.total > 0) download.bytes * 100 / download.total else 0
                                    "Downloading… $percent%"
                                }
                                download is DownloadState.Failed -> "${download.message} Tap to try again."
                                else -> bookSummary(book) + " · Tap to download"
                            }
                            val canStart = !onPhone && download !is DownloadState.Running
                            ListRow(
                                title = book.title,
                                detail = detail,
                                onClick = if (canStart) ({ viewModel.download(book) }) else null,
                            )
                        }
                    }
                }
            }
            LightBottomBar(
                items = listOf(
                    LightBarButton.LightIcon(
                        icon = LightIcons.REFRESH,
                        onClick = viewModel::load,
                        contentDescription = "Refresh",
                    ),
                ),
            )
        }
    }
}

internal fun bookSummary(book: Book): String {
    val parts = mutableListOf<String>()
    if (book.durationMs > 0) parts += BookMath.hoursMinutes(book.durationMs)
    parts += "${book.chapters.size} chapters"
    parts += BookMath.size(book.totalBytes)
    return parts.joinToString(" · ")
}
