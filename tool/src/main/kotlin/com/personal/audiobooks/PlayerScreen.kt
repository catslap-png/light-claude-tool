package com.personal.audiobooks

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.lifecycle.viewModelScope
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
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PlayerViewModel internal constructor(
    private val bookId: String,
    private val audio: LightAudio,
    private val library: LocalLibrary,
    private val settings: Settings,
) : LightViewModel<Unit>() {

    private val _missing = MutableStateFlow(false)
    /** True if the book isn't on the phone (deleted meanwhile). */
    val missing: StateFlow<Boolean> = _missing

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        BookPlayer.connect(audio, library, settings)
        viewModelScope.launch {
            val book = withContext(Dispatchers.IO) { library.readBook(bookId) }
            if (book == null) {
                _missing.value = true
            } else {
                BookPlayer.open(book)
            }
        }
    }

    fun delete(onDone: () -> Unit) {
        BookPlayer.unload(bookId)
        viewModelScope.launch {
            withContext(Dispatchers.IO) { library.delete(bookId) }
            onDone()
        }
    }
}

class PlayerScreen(
    private val sealedActivity: SealedLightActivity,
    private val bookId: String,
) : LightScreen<Unit, PlayerViewModel>(sealedActivity) {

    override val viewModelClass: Class<PlayerViewModel>
        get() = PlayerViewModel::class.java

    override fun createViewModel() = PlayerViewModel(
        bookId = bookId,
        audio = DefaultLightAudio(sealedActivity),
        library = LocalLibrary(lightContext.filesDir),
        settings = Settings(lightContext.dataStore),
    )

    private fun openChapters() {
        navigateTo<Unit>(screenFactory = { ChaptersScreen(it) })
    }

    private fun confirmDelete(title: String) {
        navigateTo<Boolean>(screenFactory = { ConfirmDeleteScreen(it, title) }) { confirmed ->
            if (confirmed) viewModel.delete { goBack() }
        }
    }

    @Composable
    override fun Content() {
        val book by BookPlayer.book.collectAsState()
        val missing by viewModel.missing.collectAsState()
        val fileIndex by BookPlayer.fileIndex.collectAsState()
        val position by BookPlayer.positionMs.collectAsState()
        val fileDuration by BookPlayer.durationMs.collectAsState()
        val playing by BookPlayer.isPlaying.collectAsState()
        val speed by BookPlayer.speed.collectAsState()
        val problem by BookPlayer.problem.collectAsState()
        val error by BookPlayer.error.collectAsState()

        val shown = book?.takeIf { it.id == bookId && fileIndex in it.files.indices }

        Page {
            LightTopBar(
                leftButton = LightBarButton.LightIcon(
                    icon = LightIcons.BACK,
                    onClick = { goBack() },
                    contentDescription = "Back",
                ),
                center = LightTopBarCenter.Text(shown?.title ?: ""),
                rightButton = if (shown != null && shown.chapters.size > 1) {
                    LightBarButton.LightIcon(
                        icon = LightIcons.LIST,
                        onClick = ::openChapters,
                        contentDescription = "Chapters",
                    )
                } else {
                    null
                },
            )
            LightScrollView(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 1f.gridUnitsAsDp()),
            ) {
                when {
                    missing -> Hint("This book isn't on the phone any more.")
                    shown == null -> Hint(problem ?: "Opening…")
                    else -> {
                        val spot = Spot(fileIndex, position)
                        val durations = shown.files.mapIndexed { i, f ->
                            if (i == fileIndex && fileDuration > 0) fileDuration else f.durationMs
                        }
                        val chapterIndex = BookMath.chapterIndexAt(shown.chapters, spot)
                        val chapter = shown.chapters.getOrNull(chapterIndex)
                        val chapterStart = chapter?.takeIf { it.file == fileIndex }?.startMs ?: 0L
                        val chapterEnd = BookMath.chapterEndMs(shown.chapters, durations, spot)
                        val inChapter = position - chapterStart
                        val chapterLength = chapterEnd?.let { it - chapterStart }

                        Spacer(Modifier.height(1f.gridUnitsAsDp()))
                        LightText(
                            text = chapter?.title ?: shown.title,
                            variant = LightTextVariant.Heading,
                            align = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (shown.chapters.size > 1) {
                            LightText(
                                text = "Chapter ${chapterIndex + 1} of ${shown.chapters.size}",
                                variant = LightTextVariant.Detail,
                                lighten = true,
                                align = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(Modifier.height(1f.gridUnitsAsDp()))
                        LightText(
                            text = BookMath.clock(inChapter) +
                                (chapterLength?.let { " / " + BookMath.clock(it) } ?: ""),
                            variant = LightTextVariant.Copy,
                            monospace = true,
                            align = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (shown.durationMs > 0 && durations.none { it <= 0 }) {
                            val elapsed = BookMath.elapsedInBook(durations, spot)
                            val total = durations.sum()
                            val percent = (elapsed * 100 / total).coerceIn(0, 100)
                            LightText(
                                text = "${BookMath.hoursMinutes(total - elapsed)} left in book · $percent%",
                                variant = LightTextVariant.Detail,
                                lighten = true,
                                align = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(Modifier.height(1f.gridUnitsAsDp()))
                        if (shown.chapters.size > 1) {
                            Row(Modifier.fillMaxWidth()) {
                                TextButton(
                                    text = "PREV CHAPTER",
                                    modifier = Modifier.weight(1f),
                                    onClick = BookPlayer::previousChapter,
                                )
                                TextButton(
                                    text = "NEXT CHAPTER",
                                    modifier = Modifier.weight(1f),
                                    onClick = BookPlayer::nextChapter,
                                )
                            }
                        }
                        TextButton(
                            text = "SPEED ${BookMath.speedLabel(speed)}",
                            modifier = Modifier.fillMaxWidth(),
                            onClick = BookPlayer::cycleSpeed,
                        )
                        (problem ?: error?.let { "Can't play this file (${it.kind}). Try PREV or NEXT CHAPTER, or delete and download the book again." })?.let {
                            LightText(
                                text = it,
                                variant = LightTextVariant.Detail,
                                align = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(vertical = 1f.gridUnitsAsDp()),
                            )
                        }
                        Spacer(Modifier.height(2f.gridUnitsAsDp()))
                        LightText(
                            text = "DELETE FROM PHONE",
                            variant = LightTextVariant.Fine,
                            lighten = true,
                            align = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .lightClickable { confirmDelete(shown.title) }
                                .padding(vertical = 1f.gridUnitsAsDp()),
                        )
                    }
                }
            }
            LightBottomBar(
                items = listOf(
                    LightBarButton.Text(
                        text = "-30s",
                        contentDescription = "Back 30 seconds",
                        enabled = shown != null,
                        onClick = BookPlayer::skipBack,
                    ),
                    LightBarButton.LightIcon(
                        icon = if (playing) LightIcons.PAUSE else LightIcons.PLAY,
                        onClick = BookPlayer::togglePlay,
                        contentDescription = if (playing) "Pause" else "Play",
                        enabled = shown != null,
                    ),
                    LightBarButton.Text(
                        text = "+30s",
                        contentDescription = "Forward 30 seconds",
                        enabled = shown != null,
                        onClick = BookPlayer::skipForward,
                    ),
                ),
            )
        }
    }
}
