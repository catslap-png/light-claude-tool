package com.personal.askclaude

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

@Serializable
internal data class Turn(val question: String, val answer: String)

/** Everything the tool keeps on the phone, in the tool's private storage. */
internal class Settings(private val dataStore: DataStore<Preferences>) {
    private object Keys {
        val RELAY_URL = stringPreferencesKey("relay_url")
        val RELAY_KEY = stringPreferencesKey("relay_key")
        val SESSION_ID = stringPreferencesKey("session_id")
        val TURNS = stringPreferencesKey("turns_json")
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val turnsSerializer = ListSerializer(Turn.serializer())

    suspend fun relayUrl(): String = dataStore.data.first()[Keys.RELAY_URL].orEmpty()
    suspend fun relayKey(): String = dataStore.data.first()[Keys.RELAY_KEY].orEmpty()
    suspend fun sessionId(): String? = dataStore.data.first()[Keys.SESSION_ID]

    suspend fun turns(): List<Turn> {
        val raw = dataStore.data.first()[Keys.TURNS] ?: return emptyList()
        return runCatching { json.decodeFromString(turnsSerializer, raw) }.getOrDefault(emptyList())
    }

    suspend fun setRelayUrl(value: String) = dataStore.edit { it[Keys.RELAY_URL] = value.trim() }
    suspend fun setRelayKey(value: String) = dataStore.edit { it[Keys.RELAY_KEY] = value.trim() }

    suspend fun saveConversation(sessionId: String?, turns: List<Turn>) = dataStore.edit { prefs ->
        if (sessionId == null) prefs.remove(Keys.SESSION_ID) else prefs[Keys.SESSION_ID] = sessionId
        // keep the last 20 exchanges on the phone; the full thread stays on the laptop
        prefs[Keys.TURNS] = json.encodeToString(turnsSerializer, turns.takeLast(20))
    }

    suspend fun clearConversation() = saveConversation(null, emptyList())
}
