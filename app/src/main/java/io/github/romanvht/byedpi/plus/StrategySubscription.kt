package io.github.romanvht.byedpi.plus

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Strategy list for the strategy test, downloaded from a URL (one byedpi command per line) */
object StrategySubscription {
    const val PREF_URL = "byedpi_proxytest_list_url"
    const val PREF_UPDATED = "byedpi_proxytest_list_updated"
    const val MAX_BYTES = 256 * 1024
    const val MAX_STRATEGIES = 500
    private const val TIMEOUT = 15_000

    class InvalidListException(message: String) : IOException(message)

    fun isValidUrl(url: String): Boolean {
        val parsed = try {
            URL(url.trim())
        } catch (_: Exception) {
            return false
        }
        return parsed.protocol == "https" && !parsed.host.isNullOrBlank()
    }

    /**
     * Keeps lines that look like byedpi strategies. Empty lines and # comments are skipped;
     * options the app manages itself (listen address, port, daemon mode) are not accepted.
     */
    fun parse(text: String): List<String> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") }
        .filter { it.startsWith("-") && isAcceptable(it) }
        .distinct()
        .take(MAX_STRATEGIES)
        .toList()

    private fun isAcceptable(line: String): Boolean = try {
        val options = StrategyComposer.options(line.replace("{sni}", "\"example.com\""))
        options.isNotEmpty() && options.none { it.key == null || it.key in StrategyComposer.DROPPED_OPTS }
    } catch (_: Exception) {
        false
    }

    /** Downloads and validates the list. Blocking, call from Dispatchers.IO. */
    fun download(url: String): List<String> {
        if (!isValidUrl(url)) throw InvalidListException("Only https:// links are supported")
        val connection = URL(url.trim()).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT
            connection.readTimeout = TIMEOUT
            connection.instanceFollowRedirects = true
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
            if (connection.contentLength > MAX_BYTES) throw InvalidListException("List is too large")
            val bytes = connection.inputStream.use { input ->
                val buffer = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    val count = input.read(chunk)
                    if (count < 0) break
                    buffer.write(chunk, 0, count)
                    if (buffer.size() > MAX_BYTES) throw InvalidListException("List is too large")
                }
                buffer.toByteArray()
            }
            val strategies = parse(bytes.toString(Charsets.UTF_8))
            if (strategies.isEmpty()) throw InvalidListException("No strategies found")
            return strategies
        } finally {
            connection.disconnect()
        }
    }
}
