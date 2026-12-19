package com.personal.audiobooks

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable

/** Theme + full-screen column every screen uses. */
@Composable
internal fun Page(content: @Composable ColumnScope.() -> Unit) {
    val colors by LightThemeController.colors.collectAsState()
    LightTheme(colors = colors) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(LightThemeTokens.colors.background),
            content = content,
        )
    }
}

/** A tappable two-line row: title + lighter detail. */
@Composable
internal fun ListRow(title: String, detail: String?, onClick: (() -> Unit)?) {
    val base = Modifier.fillMaxWidth()
    Column(
        modifier = (if (onClick != null) base.lightClickable(onClick = onClick) else base)
            .padding(vertical = 1f.gridUnitsAsDp()),
    ) {
        LightText(text = title, variant = LightTextVariant.Copy)
        if (!detail.isNullOrBlank()) {
            LightText(text = detail, variant = LightTextVariant.Detail, lighten = true)
        }
    }
}

@Composable
internal fun Hint(text: String) {
    LightText(
        text = text,
        variant = LightTextVariant.Copy,
        lighten = true,
        modifier = Modifier.padding(top = 1f.gridUnitsAsDp()),
    )
}

/** A word you can tap, shown in the middle of the screen. */
@Composable
internal fun TextButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    LightText(
        text = text,
        variant = LightTextVariant.Button,
        align = TextAlign.Center,
        modifier = modifier
            .lightClickable(onClick = onClick)
            .padding(vertical = 1f.gridUnitsAsDp()),
    )
}
