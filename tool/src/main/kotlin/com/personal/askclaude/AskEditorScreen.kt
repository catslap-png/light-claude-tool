package com.personal.askclaude

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.thelightphone.lp3Keyboard.ui.LayoutOptions
import com.thelightphone.lp3Keyboard.ui.viewmodel.EnQwertyLp3KeyboardViewModel
import com.thelightphone.lp3Keyboard.ui.viewmodel.Lp3KeyboardViewModel
import com.thelightphone.lp3Keyboard.ui.viewmodel.TextFieldKeyboardCallback
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.rememberKeyboardOptions
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.LocalHapticsEnabled
import com.thelightphone.sdk.ui.designVerticalPxToDp
import com.thelightphone.sdk.ui.designVerticalPxToSp
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.keyboard.LightEmbeddedLp3Keyboard

/**
 * Ask's own typing screen, used instead of the SDK's editText.
 *
 * Why: as of SDK 0.4.2 / keyboard 0.0.21, both the SDK's built-in editor and the LightOS
 * keyboard app show the text in a box that doesn't scroll, so past about two lines the text
 * (and cursor) drop out of sight behind the keyboard (light-sdk issue #345). This screen looks
 * the same but scrolls, and keeps the cursor in view while typing.
 *
 * Remove it and go back to editText once Light ships a scrolling editor.
 *
 * Finishes with the typed text when the user hits ASK; back finishes with nothing.
 */
class AskEditorScreen(sealedActivity: SealedLightActivity) :
    SimpleLightScreen<String>(sealedActivity) {

    @Composable
    override fun Content() {
        val state = rememberTextFieldState("")
        val keyboardOptions = rememberKeyboardOptions()
        val themeColors by LightThemeController.colors.collectAsState()

        val hapticsEnabled = LocalHapticsEnabled.current
        val haptics = LocalHapticFeedback.current
        val currentOnHaptic by rememberUpdatedState {
            if (hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.KeyboardTap)
        }

        // the keyboard needs the callback and the callback updates the keyboard's caps,
        // so the keyboard reaches the callback through this
        val capsTarget = remember { mutableStateOf<Lp3KeyboardViewModel<*>?>(null) }
        val keyboardCallback = remember(state) {
            TextFieldKeyboardCallback(
                state = state,
                singleLine = false,
                onHaptic = { currentOnHaptic() },
                onCapsModeChange = { caps -> capsTarget.value?.setCapsMode(caps) },
            )
        }
        val keyboard = remember(keyboardCallback) {
            EnQwertyLp3KeyboardViewModel<Unit>(
                keyboardCallback,
                keyboardOptionsFlow = keyboardOptions,
                optionsForLayout = { LayoutOptions(displayCloseButton = !it.isRootLayout) },
            )
        }
        capsTarget.value = keyboard
        // capitalize the first letter, and follow the cursor when it's moved by touch
        LaunchedEffect(keyboardCallback) {
            snapshotFlow { state.selection to state.text.toString() }
                .collect { keyboardCallback.updateCapsMode() }
        }

        var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
        val cursorInView = remember { BringIntoViewRequester() }
        // the fix: whenever the text or cursor changes, scroll so the cursor can be seen
        LaunchedEffect(cursorInView) {
            snapshotFlow { Triple(state.selection, state.text.toString(), textLayout) }
                .collect { cursorInView.bringIntoView() }
        }

        val submit = {
            val text = state.text.toString()
            if (text.isNotBlank()) goBack(text)
        }

        LightTheme(colors = themeColors) {
            val colors = LightThemeTokens.colors
            val inputStyle = inputTextStyle().copy(color = colors.content)

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.background),
            ) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(
                        icon = LightIcons.BACK,
                        onClick = { goBack() },
                    ),
                    center = LightTopBarCenter.Text("Ask"),
                    modifier = Modifier.padding(bottom = 1f.gridUnitsAsDp()),
                )

                LightScrollView(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 2f.gridUnitsAsDp()),
                    scrollState = rememberScrollState(),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            // tap the text to move the cursor there; a drag scrolls
                            .pointerInput(Unit) {
                                detectTapGestures { position ->
                                    textLayout?.let { layout ->
                                        state.edit {
                                            selection = TextRange(layout.getOffsetForPosition(position))
                                        }
                                    }
                                }
                            },
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            BasicText(
                                text = state.text.toString(),
                                style = inputStyle,
                                onTextLayout = { textLayout = it },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(modifier = Modifier.height(0.5f.gridUnitsAsDp()))
                            Spacer(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3f.designVerticalPxToDp())
                                    .background(colors.content),
                            )
                        }
                        textLayout?.let { layout ->
                            val cursorPos = state.selection.min.coerceIn(0, layout.layoutInput.text.length)
                            val rect = layout.getCursorRect(cursorPos)
                            Box(
                                modifier = Modifier
                                    .offset { IntOffset(rect.left.toInt(), rect.top.toInt()) }
                                    .width(2.dp)
                                    .height(with(LocalDensity.current) { rect.height.toDp() })
                                    .bringIntoViewRequester(cursorInView)
                                    .background(colors.content),
                            )
                        }
                    }
                }

                LightEmbeddedLp3Keyboard(
                    viewModel = keyboard,
                    additionalBottomHeight = 5f.gridUnitsAsDp(),
                    bottomBar = {
                        LightBottomBar(
                            items = listOf(LightBarButton.Text(text = "ASK", onClick = submit)),
                        )
                    },
                )
            }
        }
    }
}

/** the heading style the SDK editor uses, scaled to the screen the same way */
@Composable
private fun inputTextStyle(): TextStyle {
    val heading = LightThemeTokens.typography.heading
    return heading.copy(
        fontSize = heading.fontSize.scaledForScreen(),
        lineHeight = heading.lineHeight.scaledForScreen(),
        letterSpacing = heading.letterSpacing.scaledForScreen(),
    )
}

@Composable
private fun TextUnit.scaledForScreen(): TextUnit =
    if (this == TextUnit.Unspecified) this else value.designVerticalPxToSp()
