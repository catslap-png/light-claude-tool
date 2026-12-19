package com.personal.audiobooks

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewModelScope
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen
import com.thelightphone.sdk.textentry.LightTextEditResult
import com.thelightphone.sdk.ui.LightBarButton
import com.thelightphone.sdk.ui.LightIcons
import com.thelightphone.sdk.ui.LightScrollView
import com.thelightphone.sdk.ui.LightText
import com.thelightphone.sdk.ui.LightTextVariant
import com.thelightphone.sdk.ui.LightTopBar
import com.thelightphone.sdk.ui.LightTopBarCenter
import com.thelightphone.sdk.ui.gridUnitsAsDp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsViewModel internal constructor(
    private val settings: Settings,
) : LightViewModel<Unit>() {

    private val _url = MutableStateFlow("")
    val url: StateFlow<String> = _url

    private val _hasKey = MutableStateFlow(false)
    val hasKey: StateFlow<Boolean> = _hasKey

    private val _status = MutableStateFlow<String?>(null)
    val status: StateFlow<String?> = _status

    override fun onScreenShow(screen: SimpleLightScreen<Unit>) {
        super.onScreenShow(screen)
        viewModelScope.launch {
            _url.value = settings.serverUrl()
            _hasKey.value = settings.serverKey().isNotBlank()
        }
    }

    fun saveUrl(value: String) = viewModelScope.launch {
        settings.setServerUrl(value)
        _url.value = value.trim()
        _status.value = null
    }

    fun saveKey(value: String) = viewModelScope.launch {
        settings.setServerKey(value)
        _hasKey.value = value.isNotBlank()
        _status.value = null
    }

    fun testConnection() {
        _status.value = "Testing…"
        viewModelScope.launch {
            val url = settings.serverUrl()
            val key = settings.serverKey()
            _status.value = withContext(Dispatchers.IO) {
                try {
                    ServerClient.test(url, key)
                    "Connected to your server."
                } catch (e: ServerException) {
                    e.message ?: "Couldn't connect."
                } catch (e: Exception) {
                    "Couldn't connect."
                }
            }
        }
    }
}

class SettingsScreen(sealedActivity: SealedLightActivity) :
    LightScreen<Unit, SettingsViewModel>(sealedActivity) {

    override val viewModelClass: Class<SettingsViewModel>
        get() = SettingsViewModel::class.java

    override fun createViewModel() = SettingsViewModel(Settings(lightContext.dataStore))

    private fun editUrl(current: String) {
        editText(
            title = "Server address",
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

        Page {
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
                ListRow(
                    title = "Server address",
                    detail = url.ifBlank { "Not set" },
                    onClick = { editUrl(url) },
                )
                ListRow(
                    title = "Secret key",
                    detail = if (hasKey) "Saved" else "Not set",
                    onClick = ::editKey,
                )
                ListRow(
                    title = "Test connection",
                    detail = status ?: "Check that your server answers",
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

private const val PRIVACY_NOTICE =
    "Privacy: this tool only talks to your own book server, to list and download your books. " +
        "Your listening position, speed and books stay on this phone. Nothing is collected, " +
        "tracked or shared."
