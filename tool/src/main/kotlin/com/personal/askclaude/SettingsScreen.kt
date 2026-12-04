package com.personal.askclaude

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.ui.LightBarButton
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

class SettingsViewModel internal constructor(
    private val settings: Settings,
) : LightViewModel<Unit>() {

    private val relay = RelayClient()

    private val _url = MutableStateFlow("")
    val url: StateFlow<String> = _url

    private val _hasKey = MutableStateFlow(false)
    val hasKey: StateFlow<Boolean> = _hasKey

    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        viewModelScope.launch {
            _url.value = settings.relayUrl()
            _hasKey.value = settings.relayKey().isNotBlank()
        }
    }

    fun saveUrl(value: String) = viewModelScope.launch {
        settings.setRelayUrl(value)
        _url.value = value.trim()
        _status.value = null
    }

    fun saveKey(value: String) = viewModelScope.launch {
        settings.setRelayKey(value)
        _hasKey.value = value.isNotBlank()
        _status.value = null
    }

    fun testConnection() {
        _status.value = "Testing…"
        viewModelScope.launch {
            val result = relay.test(settings.relayUrl(), settings.relayKey())
            _status.value = result.fold(
                onSuccess = { "Connected to your laptop." },
                onFailure = { it.message ?: "Couldn't connect." },
            )
        }
    }

    override fun onCleared() {
        super.onCleared()
        relay.close()
    }
}

class SettingsScreen(sealedActivity: SealedLightActivity) :
    LightScreen<Unit, SettingsViewModel>(sealedActivity) {

    override val viewModelClass: Class<SettingsViewModel>
        get() = SettingsViewModel::class.java

    override fun createViewModel() = SettingsViewModel(Settings(lightContext.dataStore))

    private fun editUrl(current: String) {
        editText(
            title = "Relay address",
            text = current,
            singleLine = true,
            autoCapitalize = false,
            submitLabel = "SAVE",
        ) { result ->
            if (result is LightTextEditResult.Submitted) viewModel.saveUrl(result.text)
        }
    }

    private fun editKey() {
        editText(
            title = "Secret key",
            text = "",
            singleLine = true,
            autoCapitalize = false,
            password = true,
            submitLabel = "SAVE",
        ) { result ->
            if (result is LightTextEditResult.Submitted) viewModel.saveKey(result.text)
        }
    }

    @Composable
    override fun Content() {
        val url by viewModel.url.collectAsState()
        val hasKey by viewModel.hasKey.collectAsState()
        val status by viewModel.status.collectAsState()
        val themeColors by LightThemeController.colors.collectAsState()

        LightTheme(colors = themeColors) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(LightThemeTokens.colors.background),
            ) {
                LightTopBar(
                    leftButton = LightBarButton.LightIcon(
                        icon = LightIcons.BACK,
                        onClick = { goBack() },
                        contentDescription = "Back",
                    ),
                    center = LightTopBarCenter.Text("Settings"),
                )

                LightScrollView(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 1f.gridUnitsAsDp()),
                ) {
                    SettingRow(
                        label = "Relay address",
                        value = url.ifBlank { "Not set" },
                        onClick = { editUrl(url) },
                    )
                    SettingRow(
                        label = "Secret key",
                        value = if (hasKey) "Saved" else "Not set",
                        onClick = ::editKey,
                    )
                    SettingRow(
                        label = "Test connection",
                        value = status ?: "Check that the laptop answers",
                        onClick = viewModel::testConnection,
                    )
                    LightText(
                        text = PRIVACY_NOTICE,
                        variant = LightTextVariant.Detail,
                        lighten = true,
                        modifier = Modifier.padding(vertical = 1f.gridUnitsAsDp()),
                    )
                }
            }
        }
    }
}

private const val PRIVACY_NOTICE =
    "Privacy: your questions are sent only to the relay on your own laptop, which passes " +
        "them to Anthropic's Claude using your own Claude account. Answers and your last 20 " +
        "exchanges are kept on this phone. Nothing else is collected, tracked or shared."

@Composable
private fun SettingRow(label: String, value: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .lightClickable(onClick = onClick)
            .padding(vertical = 1f.gridUnitsAsDp()),
    ) {
        LightText(text = label, variant = LightTextVariant.Copy)
        LightText(text = value, variant = LightTextVariant.Detail, lighten = true)
    }
}
