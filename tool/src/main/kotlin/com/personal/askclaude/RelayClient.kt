package com.personal.askclaude

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class AskRequest(
    val question: String,
    val session_id: String? = null,
)

@Serializable
internal data class AskResponse(
    val answer: String? = null,
    val session_id: String? = null,
    val error: String? = null,
)

internal data class Answer(val text: String, val sessionId: String?)

/** Talks to claude_relay.py on the laptop. */
internal class RelayClient {
    private val client = HttpClient(OkHttp) {
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
        install(HttpTimeout) {
            // Claude can take a while, especially when it searches the web.
            requestTimeoutMillis = 180_000
            socketTimeoutMillis = 180_000
            connectTimeoutMillis = 15_000
        }
        expectSuccess = false
    }

    suspend fun ask(
        relayUrl: String,
        key: String,
        question: String,
        sessionId: String?,
    ): Result<Answer> = runCatching {
        val response = client.post("${normalize(relayUrl)}/ask") {
            header("Authorization", "Bearer $key")
            contentType(ContentType.Application.Json)
            setBody(AskRequest(question, sessionId))
        }
        if (response.status == HttpStatusCode.Unauthorized) {
            throw RelayException("Wrong secret key. Check settings.")
        }
        val body: AskResponse = try {
            response.body()
        } catch (e: Exception) {
            throw RelayException("Laptop relay sent an unexpected reply (${response.status.value}).")
        }
        body.error?.let { throw RelayException(it) }
        Answer(body.answer.orEmpty().ifBlank { "(No answer)" }, body.session_id)
    }.recoverCatching { e ->
        throw if (e is RelayException) e else RelayException(friendly(e))
    }

    suspend fun test(relayUrl: String, key: String): Result<Unit> = runCatching {
        val response = client.get("${normalize(relayUrl)}/health") {
            header("Authorization", "Bearer $key")
        }
        when (response.status) {
            HttpStatusCode.OK -> Unit
            HttpStatusCode.Unauthorized -> throw RelayException("Reached the laptop, but the key is wrong.")
            else -> throw RelayException("Laptop relay replied ${response.status.value}.")
        }
    }.recoverCatching { e ->
        throw if (e is RelayException) e else RelayException(friendly(e))
    }

    fun close() = client.close()

    private fun normalize(url: String): String {
        val trimmed = url.trim().trimEnd('/')
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed
        else "https://$trimmed"
    }

    private fun friendly(e: Throwable): String {
        val name = e::class.simpleName.orEmpty()
        return when {
            name.contains("Timeout", ignoreCase = true) ->
                "Timed out. Claude may still be thinking, or the laptop is asleep."
            name.contains("UnknownHost") || name.contains("Connect") ->
                "Can't reach the laptop. Is it on, with the relay and Funnel running?"
            else -> "Connection problem: ${e.message ?: name}"
        }
    }
}

internal class RelayException(message: String) : Exception(message)
