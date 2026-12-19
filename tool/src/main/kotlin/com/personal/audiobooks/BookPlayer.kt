package com.personal.audiobooks

import com.thelightphone.sdk.audio.LightAudio
import com.thelightphone.sdk.audio.LightAudioError
import com.thelightphone.sdk.audio.LightAudioItem
import com.thelightphone.sdk.audio.LightAudioPlayback
import com.thelightphone.sdk.audio.LightAudioPlayer
import com.thelightphone.sdk.audio.LightAudioPlayerAvailability
import com.thelightphone.sdk.audio.LightAudioPlayerException
import com.thelightphone.sdk.audio.LightAudioSource
import com.thelightphone.sdk.audio.LightAudioUsage
import com.thelightphone.sdk.audio.LightMediaMetadata
import com.thelightphone.sdk.audio.LightPlaybackState
import com.thelightphone.sdk.audio.LightPlayerSpec
import com.thelightphone.sdk.audio.NO_MEDIA_ITEM
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The one audiobook player for the whole tool.
 *
 * It lives as long as the tool's process, not just one screen, so audio keeps
 * playing after you leave the tool ("detached" playback), and it keeps saving
 * your spot while it plays: every few seconds, on every pause, skip and chapter
 * jump, and when a book ends.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal object BookPlayer {
    const val SKIP_MS = 30_000L
    private const val SAVE_EVERY_MS = 5_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val playerFlow = MutableStateFlow<LightAudioPlayer?>(null)
    private var library: LocalLibrary? = null
    private var settings: Settings? = null
    private var watching = false
    private var lastSaveAt = 0L

    private val _book = MutableStateFlow<Book?>(null)
    /** The book loaded in the player, or null. */
    val book: StateFlow<Book?> = _book

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem

    private val _speed = MutableStateFlow(1.0f)
    val speed: StateFlow<Float> = _speed

    val fileIndex: StateFlow<Int> = playerFlow
        .flatMapLatest { it?.currentMediaItemIndex ?: flowOf(NO_MEDIA_ITEM) }
        .stateIn(scope, SharingStarted.Eagerly, NO_MEDIA_ITEM)
    val positionMs: StateFlow<Long> = playerFlow
        .flatMapLatest { it?.positionMs ?: flowOf(0L) }
        .stateIn(scope, SharingStarted.Eagerly, 0L)
    val durationMs: StateFlow<Long> = playerFlow
        .flatMapLatest { it?.durationMs ?: flowOf(0L) }
        .stateIn(scope, SharingStarted.Eagerly, 0L)
    val isPlaying: StateFlow<Boolean> = playerFlow
        .flatMapLatest { it?.isPlaying ?: flowOf(false) }
        .stateIn(scope, SharingStarted.Eagerly, false)
    val playbackState: StateFlow<LightPlaybackState> = playerFlow
        .flatMapLatest { it?.playbackState ?: flowOf(LightPlaybackState.Idle) }
        .stateIn(scope, SharingStarted.Eagerly, LightPlaybackState.Idle)
    val error: StateFlow<LightAudioError?> = playerFlow
        .flatMapLatest { it?.error ?: flowOf(null) }
        .stateIn(scope, SharingStarted.Eagerly, null)

    /** Call from each screen before using the player. Safe to call many times. */
    fun connect(audio: LightAudio, library: LocalLibrary, settings: Settings) {
        this.library = library
        this.settings = settings
        startWatching()
        val current = playerFlow.value
        if (current != null && current.availability.value != LightAudioPlayerAvailability.Refused &&
            current.availability.value != LightAudioPlayerAvailability.Released
        ) {
            return
        }
        current?.let { runCatching { it.release() } }
        try {
            val player = audio.newPlayer(
                LightPlayerSpec(usage = LightAudioUsage.Speech, playback = LightAudioPlayback.Detached),
            )
            playerFlow.value = player
            _problem.value = null
            scope.launch {
                _speed.value = settings.speed()
                if (player.awaitReady()) player.speed = _speed.value
            }
        } catch (e: LightAudioPlayerException) {
            playerFlow.value = null
            _problem.value = "Couldn't start audio: ${e.message ?: "unknown problem"}"
        }
    }

    /** Spot the player is at now, for the loaded book. */
    fun currentSpot(): Spot? {
        val book = _book.value ?: return null
        val player = playerFlow.value ?: return null
        val index = player.currentMediaItemIndex.value
        if (index !in book.files.indices) return null
        // only trust the position once the player really holds this book
        if (player.queue.value.getOrNull(index)?.id != "${book.id}:$index") return null
        return Spot(index, player.positionMs.value)
    }

    /**
     * Loads [book] at its saved spot, unless it's already loaded. Saves the spot
     * of the book that was loaded before.
     */
    fun open(book: Book) {
        val lib = library ?: return
        val player = usablePlayer() ?: return
        lib.setLastBookId(book.id)
        if (_book.value?.id == book.id && fileIndex.value != NO_MEDIA_ITEM) return
        _book.value?.let { previous ->
            if (isPlaying.value) runCatching { player.pause() }
            currentSpot()?.let { saveSpot(previous, it) }
        }
        val saved = lib.progress(book.id)
        val start = if (saved.finished || saved.file !in book.files.indices) {
            Spot(0, 0L)
        } else {
            Spot(saved.file, saved.positionMs)
        }
        _book.value = book
        setQueue(player, book, start)
    }

    fun togglePlay() {
        val player = usablePlayer() ?: return
        if (_book.value == null) return
        if (isPlaying.value) {
            player.pause()
            saveNowSoon()
        } else {
            if (playbackState.value == LightPlaybackState.Ended) {
                // finished: start the book again from the beginning
                jumpTo(Spot(0, 0L), play = true)
            } else {
                player.play()
            }
        }
    }

    fun skipBack() = skipBy(-SKIP_MS)

    fun skipForward() = skipBy(SKIP_MS)

    private fun skipBy(deltaMs: Long) {
        val book = _book.value ?: return
        val spot = currentSpot() ?: return
        val durations = fileDurations(book)
        jumpTo(BookMath.skip(durations, spot, deltaMs), play = null)
    }

    fun previousChapter() {
        val book = _book.value ?: return
        val spot = currentSpot() ?: return
        jumpTo(BookMath.previousChapterTarget(book.chapters, spot), play = null)
    }

    fun nextChapter() {
        val book = _book.value ?: return
        val spot = currentSpot() ?: return
        BookMath.nextChapterTarget(book.chapters, spot)?.let { jumpTo(it, play = null) }
    }

    fun playChapter(index: Int) {
        val chapter = _book.value?.chapters?.getOrNull(index) ?: return
        jumpTo(Spot(chapter.file, chapter.startMs), play = true)
    }

    fun cycleSpeed() {
        val next = BookMath.nextSpeed(_speed.value)
        _speed.value = next
        usablePlayer()?.speed = next
        scope.launch { settings?.setSpeed(next) }
    }

    /** Stops playback and forgets the book if it's the one loaded (before deleting it). */
    fun unload(bookId: String) {
        if (_book.value?.id != bookId) return
        usablePlayer()?.let { player ->
            runCatching {
                player.pause()
                player.setMediaQueue(emptyList())
            }
        }
        _book.value = null
    }

    /** Lengths of each file: from the server's info, or the player once it knows. */
    fun fileDurations(book: Book): List<Long> {
        val playing = fileIndex.value
        return book.files.mapIndexed { index, file ->
            if (index == playing && durationMs.value > 0) durationMs.value else file.durationMs
        }
    }

    // ---- inside ----

    private fun usablePlayer(): LightAudioPlayer? {
        val player = playerFlow.value ?: return null
        val availability = player.availability.value
        if (availability == LightAudioPlayerAvailability.Refused ||
            availability == LightAudioPlayerAvailability.Released
        ) {
            return null
        }
        return player
    }

    /**
     * Goes to [target]. [play] = true starts playing, null keeps playing or
     * paused as it was. Within the same file it seeks; to another file (or
     * before the player knows the file's length) it reloads the queue at the
     * spot, so a seek can never fall back to 0:00.
     */
    private fun jumpTo(target: Spot, play: Boolean?) {
        val book = _book.value ?: return
        val player = usablePlayer() ?: return
        if (target.file !in book.files.indices) return
        val wasPlaying = isPlaying.value
        val sameFile = target.file == fileIndex.value
        val lengthKnown = durationMs.value > 0
        if (sameFile && lengthKnown) {
            player.seekTo(target.positionMs)
        } else {
            setQueue(player, book, target)
        }
        if (play == true || (play == null && wasPlaying)) player.play()
        saveSpot(book, target)
    }

    private fun setQueue(player: LightAudioPlayer, book: Book, start: Spot) {
        val lib = library ?: return
        val items = book.files.indices.map { index ->
            LightAudioItem(
                source = LightAudioSource.FileSource(lib.audioFile(book, index)),
                metadata = LightMediaMetadata(
                    title = BookMath.chapterTitleForFile(book, index),
                    artist = book.author.ifBlank { null },
                    album = book.title,
                    durationMs = book.files[index].durationMs.takeIf { it > 0 },
                ),
                id = "${book.id}:$index",
                usage = LightAudioUsage.Speech,
            )
        }
        player.setMediaQueue(items, start.file, start.positionMs)
        player.speed = _speed.value
    }

    private fun saveSpot(book: Book, spot: Spot, finished: Boolean = false) {
        val lib = library ?: return
        lastSaveAt = System.currentTimeMillis()
        runCatching {
            lib.saveProgress(book.id, Progress(spot.file, spot.positionMs, finished, lastSaveAt))
        }
    }

    /** Saves after the player has reported its final position. */
    private fun saveNowSoon() {
        scope.launch {
            delay(300)
            val book = _book.value ?: return@launch
            currentSpot()?.let { saveSpot(book, it) }
        }
    }

    private fun startWatching() {
        if (watching) return
        watching = true
        // while playing: save every few seconds
        scope.launch {
            positionMs.collect {
                if (!isPlaying.value) return@collect
                val now = System.currentTimeMillis()
                if (now - lastSaveAt < SAVE_EVERY_MS) return@collect
                val book = _book.value ?: return@collect
                currentSpot()?.let { saveSpot(book, it) }
            }
        }
        // paused from anywhere (the tool, the lock screen, headphones unplugged): save
        scope.launch {
            var wasPlaying = false
            isPlaying.collect { playing ->
                if (wasPlaying && !playing) saveNowSoon()
                wasPlaying = playing
            }
        }
        // finished the book: remember that
        scope.launch {
            playbackState.collect { state ->
                if (state != LightPlaybackState.Ended) return@collect
                val book = _book.value ?: return@collect
                val last = book.files.lastIndex
                saveSpot(book, Spot(last, fileDurations(book).getOrElse(last) { 0L }), finished = true)
            }
        }
    }
}
