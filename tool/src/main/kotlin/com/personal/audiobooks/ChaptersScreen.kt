package com.personal.audiobooks

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp

/** Every chapter of the loaded book. Tap one to play it from its start. */
class ChaptersScreen(sealedActivity: SealedLightActivity) : SimpleLightScreen<Unit>(sealedActivity) {

    @Composable
    override fun Content() {
        val book by BookPlayer.book.collectAsState()
        val fileIndex by BookPlayer.fileIndex.collectAsState()
        val position by BookPlayer.positionMs.collectAsState()

        Page {
            LightTopBar(
                leftButton = LightBarButton.LightIcon(
                    icon = LightIcons.BACK,
                    onClick = { goBack() },
                    contentDescription = "Back",
                ),
                center = LightTopBarCenter.Text("Chapters"),
            )
            LightScrollView(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 1f.gridUnitsAsDp()),
            ) {
                val current = book
                if (current == null) {
                    Hint("No book is open.")
                } else {
                    val durations = current.files.map { it.durationMs }
                    val playingIndex = BookMath.chapterIndexAt(current.chapters, Spot(fileIndex, position))
                    current.chapters.forEachIndexed { index, chapter ->
                        val startsAt = BookMath.elapsedInBook(durations, Spot(chapter.file, chapter.startMs))
                        val known = durations.take(chapter.file).none { it <= 0 }
                        val detail = buildString {
                            if (index == playingIndex) append("Playing now")
                            if (known) {
                                if (isNotEmpty()) append(" · ")
                                append("starts at ${BookMath.clock(startsAt)}")
                            }
                        }
                        ListRow(
                            title = "${index + 1}. ${chapter.title}",
                            detail = detail,
                            onClick = {
                                BookPlayer.playChapter(index)
                                goBack()
                            },
                        )
                    }
                }
            }
        }
    }
}

/** "Delete this book from the phone?" Returns true when confirmed. */
class ConfirmDeleteScreen(
    sealedActivity: SealedLightActivity,
    private val title: String,
) : SimpleLightScreen<Boolean>(sealedActivity) {

    @Composable
    override fun Content() {
        Page {
            LightTopBar(
                leftButton = LightBarButton.LightIcon(
                    icon = LightIcons.BACK,
                    onClick = { goBack() },
                    contentDescription = "Back",
                ),
                center = LightTopBarCenter.Text("Delete book"),
            )
            LightScrollView(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 1f.gridUnitsAsDp()),
            ) {
                LightText(
                    text = "Delete \"$title\" from the phone? Your place in it is forgotten too. " +
                        "It stays on your server, so you can download it again.",
                    variant = LightTextVariant.Paragraph,
                    modifier = Modifier.padding(top = 1f.gridUnitsAsDp()),
                )
            }
            LightBottomBar(
                items = listOf(
                    LightBarButton.Text(text = "KEEP", onClick = { goBack(false) }),
                    LightBarButton.Text(text = "DELETE", onClick = { goBack(true) }),
                ),
            )
        }
    }
}
