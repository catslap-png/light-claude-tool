package com.personal.audiobooks

import java.util.Locale

/** A place in a book: file number + position inside that file. */
internal data class Spot(val file: Int, val positionMs: Long)

/**
 * Plain calculations about chapters and positions. Nothing here touches the
 * phone, so it is easy to check.
 */
internal object BookMath {
    /** Going back within this long after a chapter starts goes to the previous chapter. */
    const val RESTART_GRACE_MS = 3_000L

    /** Index of the chapter playing at [spot], or 0 for an empty list. */
    fun chapterIndexAt(chapters: List<Chapter>, spot: Spot): Int {
        var found = 0
        chapters.forEachIndexed { index, chapter ->
            val started = chapter.file < spot.file ||
                (chapter.file == spot.file && chapter.startMs <= spot.positionMs)
            if (started) found = index
        }
        return found
    }

    /** Start of this chapter, or of the previous one if this one only just started. */
    fun previousChapterTarget(chapters: List<Chapter>, spot: Spot): Spot {
        if (chapters.isEmpty()) return Spot(spot.file, 0)
        val index = chapterIndexAt(chapters, spot)
        val current = chapters[index]
        val intoChapter = if (current.file == spot.file) spot.positionMs - current.startMs else Long.MAX_VALUE
        val target = if (intoChapter > RESTART_GRACE_MS || index == 0) current else chapters[index - 1]
        return Spot(target.file, target.startMs)
    }

    /** Start of the next chapter, or null on the last chapter. */
    fun nextChapterTarget(chapters: List<Chapter>, spot: Spot): Spot? {
        val next = chapters.getOrNull(chapterIndexAt(chapters, spot) + 1) ?: return null
        return Spot(next.file, next.startMs)
    }

    /**
     * Moves [deltaMs] from [spot] (negative = back), crossing into the previous or
     * next file when a book is split into files and their lengths are known.
     * [durations] holds each file's length in ms (0 = unknown).
     */
    fun skip(durations: List<Long>, spot: Spot, deltaMs: Long): Spot {
        val target = spot.positionMs + deltaMs
        val currentDuration = durations.getOrElse(spot.file) { 0L }
        if (target < 0) {
            val previousDuration = durations.getOrElse(spot.file - 1) { 0L }
            return if (spot.file > 0 && previousDuration > 0) {
                Spot(spot.file - 1, (previousDuration + target).coerceAtLeast(0L))
            } else {
                Spot(spot.file, 0L)
            }
        }
        if (currentDuration > 0 && target >= currentDuration) {
            val hasNext = spot.file + 1 < durations.size
            return if (hasNext) {
                val nextDuration = durations[spot.file + 1]
                val overflow = target - currentDuration
                Spot(spot.file + 1, if (nextDuration > 0) overflow.coerceAtMost(nextDuration) else overflow)
            } else {
                Spot(spot.file, currentDuration)
            }
        }
        return Spot(spot.file, target)
    }

    /** Time listened from the start of the book to [spot]. */
    fun elapsedInBook(durations: List<Long>, spot: Spot): Long =
        durations.take(spot.file.coerceAtLeast(0)).sum() + spot.positionMs

    /** Where the chapter at [spot] ends inside its file, or null if unknown. */
    fun chapterEndMs(chapters: List<Chapter>, durations: List<Long>, spot: Spot): Long? {
        val index = chapterIndexAt(chapters, spot)
        val chapter = chapters.getOrNull(index) ?: return null
        val next = chapters.getOrNull(index + 1)
        if (next != null && next.file == chapter.file) return next.startMs
        return durations.getOrElse(chapter.file) { 0L }.takeIf { it > 0 }
    }

    /** Name to show for file [index]: its first chapter's title, or the book's title. */
    fun chapterTitleForFile(book: Book, index: Int): String =
        book.chapters.firstOrNull { it.file == index }?.title?.takeIf { book.files.size > 1 } ?: book.title

    /** "1:02:03" or "2:03". */
    fun clock(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L)) / 1000
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.US, "%d:%02d", minutes, seconds)
        }
    }

    /** "5h 12m" or "12m". */
    fun hoursMinutes(ms: Long): String {
        val totalMinutes = (ms.coerceAtLeast(0L) + 30_000) / 60_000
        val hours = totalMinutes / 60
        val minutes = totalMinutes % 60
        return if (hours > 0) "${hours}h ${minutes}m" else "${minutes}m"
    }

    /** "120 MB" or "1.4 GB". */
    fun size(bytes: Long): String =
        if (bytes >= 1_000_000_000L) String.format(Locale.US, "%.1f GB", bytes / 1e9) else "${(bytes + 500_000) / 1_000_000} MB"

    /** Speeds the speed button steps through. */
    val SPEEDS = listOf(0.8f, 1.0f, 1.1f, 1.2f, 1.3f, 1.5f, 1.75f, 2.0f)

    fun nextSpeed(current: Float): Float {
        val index = SPEEDS.indexOfFirst { kotlin.math.abs(it - current) < 0.01f }
        return SPEEDS[(index + 1).mod(SPEEDS.size)]
    }

    /** "1.25x" style label without trailing zeros. */
    fun speedLabel(speed: Float): String {
        val text = String.format(Locale.US, "%.2f", speed).trimEnd('0').trimEnd('.')
        return "${text}x"
    }
}
