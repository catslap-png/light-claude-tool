package com.personal.audiobooks

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal class ServerException(message: String) : Exception(message)

/**
 * Talks to book_server.py on your own server. Blocking calls: run them on
 * Dispatchers.IO.
 */
internal object ServerClient {
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 60_000
    private const val DEFAULT_PORT = 8443

    /**
     * Accepts "name.ts.net", "https://name.ts.net:8443/", or a pasted page
     * address, and returns "https://name.ts.net:8443". Port 8443 is added when
     * no port is given, because the book server shares its address with Ask.
     */
    fun baseUrl(raw: String): String {
        var text = raw.trim()
        if (text.isEmpty()) throw ServerException("Enter the server address in settings.")
        if (!text.startsWith("http://") && !text.startsWith("https://")) text = "https://$text"
        val uri = try {
            URI(text)
        } catch (e: Exception) {
            throw ServerException("The server address doesn't look right.")
        }
        val host = uri.host ?: throw ServerException("The server address doesn't look right.")
        val port = if (uri.port > 0) uri.port else DEFAULT_PORT
        return "${uri.scheme}://$host:$port"
    }

    fun test(url: String, key: String) {
        get(url, key, "/api/health").use { }
    }

    fun listBooks(url: String, key: String): List<Book> {
        val text = get(url, key, "/api/books").use { it.readText() }
        return try {
            json.decodeFromString(BookList.serializer(), text).books
        } catch (e: Exception) {
            throw ServerException("The server sent something unexpected.")
        }
    }

    /**
     * Downloads one file into [target], resuming a partly downloaded copy.
     * [onProgress] gets the bytes on the phone so far.
     */
    fun downloadFile(
        url: String,
        key: String,
        bookId: String,
        index: Int,
        target: File,
        expectedBytes: Long,
        onProgress: (Long) -> Unit,
    ) {
        if (target.isFile && target.length() == expectedBytes) {
            onProgress(expectedBytes)
            return
        }
        target.parentFile?.mkdirs()
        val partial = File(target.parentFile, target.name + ".part")
        var have = if (partial.isFile) partial.length() else 0L
        if (expectedBytes > 0 && have > expectedBytes) {
            partial.delete()
            have = 0L
        }
        if (expectedBytes <= 0 || have < expectedBytes) {
            val connection = open(url, key, "/api/books/$bookId/files/$index")
            try {
                if (have > 0) connection.setRequestProperty("Range", "bytes=$have-")
                val code = connection.responseCode
                checkStatus(connection, code)
                val append = code == HttpURLConnection.HTTP_PARTIAL && have > 0
                if (!append) have = 0L
                connection.inputStream.use { input ->
                    java.io.FileOutputStream(partial, append).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var lastReport = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            have += read
                            if (have - lastReport >= 256 * 1024) {
                                lastReport = have
                                onProgress(have)
                            }
                        }
                    }
                }
            } catch (e: ServerException) {
                throw e
            } catch (e: Exception) {
                throw ServerException(friendly(e))
            } finally {
                connection.disconnect()
            }
        }
        if (expectedBytes > 0 && partial.length() != expectedBytes) {
            throw ServerException("Download was cut off. Tap the book to try again.")
        }
        if (target.exists()) target.delete()
        if (!partial.renameTo(target)) throw ServerException("Couldn't save the file on the phone.")
        onProgress(target.length())
    }

    private class Body(private val connection: HttpURLConnection) : AutoCloseable {
        fun readText(): String = connection.inputStream.bufferedReader().use { it.readText() }
        override fun close() = connection.disconnect()
    }

    private fun get(url: String, key: String, path: String): Body {
        val connection = open(url, key, path)
        try {
            checkStatus(connection, connection.responseCode)
        } catch (e: ServerException) {
            connection.disconnect()
            throw e
        } catch (e: Exception) {
            connection.disconnect()
            throw ServerException(friendly(e))
        }
        return Body(connection)
    }

    private fun open(url: String, key: String, path: String): HttpURLConnection {
        if (key.isBlank()) throw ServerException("Enter the secret key in settings.")
        val connection = try {
            URI(baseUrl(url) + path).toURL().openConnection() as HttpURLConnection
        } catch (e: ServerException) {
            throw e
        } catch (e: Exception) {
            throw ServerException(friendly(e))
        }
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Authorization", "Bearer ${key.trim()}")
        return connection
    }

    private fun checkStatus(connection: HttpURLConnection, code: Int) {
        when (code) {
            HttpURLConnection.HTTP_OK, HttpURLConnection.HTTP_PARTIAL -> Unit
            HttpURLConnection.HTTP_UNAUTHORIZED -> throw ServerException("Reached the server, but the key is wrong.")
            HttpURLConnection.HTTP_NOT_FOUND -> {
                connection.disconnect()
                throw ServerException("The server didn't know that address. Check the port is 8443.")
            }
            else -> throw ServerException("The server replied $code.")
        }
    }

    private fun friendly(e: Throwable): String = when (e) {
        is UnknownHostException -> "Can't find the server. Check the address and your connection."
        is SocketTimeoutException -> "The server took too long to answer."
        is SSLException -> "Secure connection failed. Check the address."
        is IOException -> "Connection problem: ${e.message ?: "no details"}"
        else -> "Something went wrong: ${e.message ?: "no details"}"
    }
}
