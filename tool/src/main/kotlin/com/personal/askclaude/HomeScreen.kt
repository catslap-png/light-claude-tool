package com.personal.askclaude

import android.content.ClipData
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.InitialScreen
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightBottomBar
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTheme
import com.thelightphone.sdk.ui.LightThemeController
import com.thelightphone.sdk.ui.LightThemeTokens
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import com.thelightphone.sdk.ui.lightClickable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class HomeViewModel internal constructor(
    private val settings: Settings,
) : LightViewModel<Unit>() {

    private val relay = RelayClient()

    private val _turns = MutableStateFlow<List<Turn>>(emptyList())
    internal val turns: StateFlow<List<Turn>> = _turns

    /** question waiting for an answer, shown while Claude thinks */
    private val _pending = MutableStateFlow<String?>(null)
    val pending: StateFlow<String?> = _pending

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _configured = MutableStateFlow(true)
    val configured: StateFlow<Boolean> = _configured

    private var sessionId: String? = null

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        viewModelScope.launch {
            _configured.value = settings.relayUrl().isNotBlank() && settings.relayKey().isNotBlank()
            if (_pending.value == null) {
                sessionId = settings.sessionId()
                _turns.value = settings.turns()
            }
        }
    }

    fun ask(question: String) {
        val q = question.trim()
        if (q.isEmpty() || _pending.value != null) return
        _error.value = null
        _pending.value = q
        viewModelScope.launch {
            val result = relay.ask(settings.relayUrl(), settings.relayKey(), q, sessionId)
            result.onSuccess { answer ->
                sessionId = answer.sessionId ?: sessionId
                _turns.value = _turns.value + Turn(q, answer.text)
                settings.saveConversation(sessionId, _turns.value)
            }.onFailure { e ->
                _error.value = e.message ?: "Something went wrong."
                if (e.message?.contains("expired") == true) {
                    sessionId = null
                    settings.saveConversation(null, _turns.value)
                }
            }
            _pending.value = null
        }
    }

    fun newConversation() {
        if (_pending.value != null) return
        sessionId = null
        _turns.value = emptyList()
        _error.value = null
        viewModelScope.launch { settings.clearConversation() }
    }

    override fun onCleared() {
        super.onCleared()
        relay.close()
    }
}

@InitialScreen
class HomeScreen(sealedActivity: SealedLightActivity) :
    LightScreen<Unit, HomeViewModel>(sealedActivity) {

    override val viewModelClass: Class<HomeViewModel>
        get() = HomeViewModel::class.java

    override fun createViewModel() = HomeViewModel(Settings(lightContext.dataStore))

    private fun openAsk() {
        editText(title = "Ask", text = "", submitLabel = "ASK") { result ->
            if (result is LightTextEditResult.Submitted) viewModel.ask(result.text)
        }
    }

    private fun openSettings() {
        navigateTo<Unit>(screenFactory = { SettingsScreen(it) })
    }

    @Composable
    override fun Content() {
        val turns by viewModel.turns.collectAsState()
        val pending by viewModel.pending.collectAsState()
        val error by viewModel.error.collectAsState()
        val configured by viewModel.configured.collectAsState()
        val themeColors by LightThemeController.colors.collectAsState()
        val scrollState = rememberScrollState()

        // keep the newest exchange in view
        LaunchedEffect(turns.size, pending, error) {
            scrollState.scrollTo(scrollState.maxValue)
        }

        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                LightTopBar(center = LightTopBarCenter.Text("Ask"))

                LightScrollView(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 1f.gridUnitsAsDp()),
                    scrollState = scrollState,
                ) {
                    when {
                        !configured -> Hint("Open settings and enter your laptop's relay address and secret key.")
                        turns.isEmpty() && pending == null && error == null ->
                            Hint("Tap ASK to start.")
                    }

                    turns.forEach { turn -> Exchange(turn.question, turn.answer) }
                    if (pending == null) turns.lastOrNull()?.let { CopyButton(it.answer) }

                    pending?.let { Exchange(it, "Thinking…", answerLighten = true) }

                    error?.let {
                        LightText(
                            text = it,
                            variant = LightTextVariant.Detail,
                            modifier = Modifier.padding(bottom = 1f.gridUnitsAsDp()),
                        )
                    }
                }

                LightBottomBar(
                    items = listOf(
                        LightBarButton.LightIcon(
                            icon = LightIcons.SETTINGS,
                            onClick = ::openSettings,
                            contentDescription = "Settings",
                        ),
                        LightBarButton.Text(
                            text = "ASK",
                            enabled = configured && pending == null,
                            onClick = ::openAsk,
                        ),
                        LightBarButton.LightIcon(
                            icon = LightIcons.REFRESH,
                            onClick = viewModel::newConversation,
                            contentDescription = "New conversation",
                            enabled = pending == null && turns.isNotEmpty(),
                        ),
                    ),
                )
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    LightText(
        text = text,
        variant = LightTextVariant.Copy,
        lighten = true,
        modifier = Modifier.padding(top = 1f.gridUnitsAsDp()),
    )
}

@Composable
private fun Exchange(question: String, answer: String, answerLighten: Boolean = false) {
    LightText(
        text = question,
        variant = LightTextVariant.Detail,
        lighten = true,
        modifier = Modifier.padding(top = 1f.gridUnitsAsDp(), bottom = 0.5f.gridUnitsAsDp()),
    )
    LightText(
        text = answer,
        variant = LightTextVariant.Paragraph,
        lighten = answerLighten,
        modifier = Modifier.padding(bottom = 1f.gridUnitsAsDp()),
    )
}

/** Copies the newest answer (e.g. a drafted reply) so it can be pasted into Messages. */
@Composable
private fun CopyButton(answer: String) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var copied by remember(answer) { mutableStateOf(false) }
    LightText(
        text = if (copied) "COPIED" else "COPY",
        variant = LightTextVariant.Detail,
        modifier = Modifier
            .lightClickable {
                scope.launch {
                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Ask", answer)))
                    copied = true
                }
            }
            .padding(top = 0.5f.gridUnitsAsDp(), bottom = 1f.gridUnitsAsDp()),
    )
}
