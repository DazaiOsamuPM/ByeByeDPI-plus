package io.github.romanvht.byedpi.plus

import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Finds out how a site is blocked, connecting directly (the app itself is excluded from its VPN):
 * DNS answer compared with DNS-over-HTTPS, TCP connection to the real address, TLS handshake
 * with the site name (SNI) and reading the response, which shows a connection freezing after ~16 KB.
 */
object BlockDiagnostics {
    const val MAX_SITES = 10
    private const val TIMEOUT = 6_000
    private const val READ_LIMIT = 64 * 1024
    private const val PARALLEL = 4

    enum class Step { OK, TIMEOUT, RESET, REFUSED, ERROR, SKIPPED }

    enum class Verdict {
        /** Opens without any bypass */
        OK,
        /** Connection reset during the TLS handshake: DPI looks at the site name */
        SNI_RESET,
        /** TLS handshake never finishes: DPI drops packets after seeing the site name */
        SNI_TIMEOUT,
        /** Handshake passes, then the connection freezes or is reset after a few kilobytes */
        FREEZE,
        /** TLS handshake fails with a certificate or protocol error: a stub page or interception */
        TLS_ERROR,
        /** The server address does not answer at all: blocking by IP, a DPI bypass will not help */
        IP_BLOCK,
        /** No address could be found */
        NO_ADDRESS,
    }

    data class SiteReport(
        val site: String,
        val host: String,
        val verdict: Verdict,
        /** The system resolver gave a fake or empty answer while DNS-over-HTTPS found the site */
        val dnsSpoofed: Boolean,
        val systemIps: List<String>,
        val dohIps: List<String>,
        val tcp: Step,
        val tls: Step,
        val bytesRead: Int,
    )

    /** Addresses that real public sites never resolve to: ISP stub answers */
    fun isBogon(ip: String): Boolean {
        val parts = ip.split('.').map { it.toIntOrNull() ?: return false }
        if (parts.size != 4 || parts.any { it !in 0..255 }) return false
        val (a, b) = parts
        return a == 0 || a == 10 || a == 127 || a >= 224 ||
            a == 169 && b == 254 ||
            a == 172 && b in 16..31 ||
            a == 192 && b == 168 ||
            a == 100 && b in 64..127 ||
            a == 198 && b in 18..19
    }

    fun dnsSpoofed(systemIps: List<String>, dohIps: List<String>): Boolean {
        val realAnswer = dohIps.any { !isBogon(it) }
        if (!realAnswer) return false
        return systemIps.isEmpty() || systemIps.all { isBogon(it) }
    }

    fun classify(addressFound: Boolean, tcp: Step, tls: Step, read: Step, bytesRead: Int): Verdict = when {
        !addressFound -> Verdict.NO_ADDRESS
        tcp != Step.OK -> Verdict.IP_BLOCK
        tls == Step.RESET -> Verdict.SNI_RESET
        tls == Step.TIMEOUT -> Verdict.SNI_TIMEOUT
        tls != Step.OK -> Verdict.TLS_ERROR
        (read == Step.TIMEOUT || read == Step.RESET) && bytesRead < READ_LIMIT -> Verdict.FREEZE
        else -> Verdict.OK
    }

    /** IPv4 addresses from a DNS-over-HTTPS JSON answer (RFC 8427 style, as Cloudflare and Google return) */
    fun parseDohAnswer(json: String): List<String> = try {
        val answers = JsonParser.parseString(json).asJsonObject.getAsJsonArray("Answer") ?: return emptyList()
        answers.mapNotNull { element ->
            val item = element.asJsonObject
            if (item.get("type")?.asInt != 1) null else item.get("data")?.asString?.trim()
        }.filter { ip -> ip.split('.').size == 4 && ip.split('.').all { it.toIntOrNull() in 0..255 } }
    } catch (_: Exception) {
        emptyList()
    }

    suspend fun run(sites: List<String>, onProgress: suspend (done: Int, total: Int) -> Unit = { _, _ -> }): List<SiteReport> =
        withContext(Dispatchers.IO) {
            val targets = sites.mapNotNull { site -> StrategyComposer.normalizeHost(site)?.let { site to it } }
                .distinctBy { it.second }
                .take(MAX_SITES)
            val slots = Semaphore(PARALLEL)
            val done = AtomicInteger()
            coroutineScope {
                targets.map { (site, host) ->
                    async {
                        slots.withPermit {
                            check(site, host).also { onProgress(done.incrementAndGet(), targets.size) }
                        }
                    }
                }.awaitAll()
            }
        }

    private fun check(site: String, host: String): SiteReport {
        val systemIps = try {
            InetAddress.getAllByName(host).filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
        } catch (_: UnknownHostException) {
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        val dohIps = resolveDoh(host)
        val spoofed = dnsSpoofed(systemIps, dohIps)
        // connect to a real address: the spoofed one would only show the stub
        val target = (if (spoofed) dohIps else systemIps.ifEmpty { dohIps }).firstOrNull { !isBogon(it) }
            ?: return SiteReport(site, host, Verdict.NO_ADDRESS, spoofed, systemIps, dohIps,
                Step.SKIPPED, Step.SKIPPED, 0)

        var tcp = Step.SKIPPED
        var tls = Step.SKIPPED
        var read = Step.SKIPPED
        var bytes = 0
        val socket = Socket()
        try {
            tcp = step { socket.connect(InetSocketAddress(target, 443), TIMEOUT) }
            if (tcp == Step.OK) {
                socket.soTimeout = TIMEOUT
                val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory)
                    .createSocket(socket, host, 443, true) as SSLSocket
                ssl.soTimeout = TIMEOUT
                tls = step { ssl.startHandshake() }
                if (tls == Step.OK) {
                    read = step {
                        ssl.outputStream.apply {
                            write("GET / HTTP/1.1\r\nHost: $host\r\nUser-Agent: Mozilla/5.0\r\nAccept: */*\r\nConnection: close\r\n\r\n"
                                .toByteArray(Charsets.US_ASCII))
                            flush()
                        }
                        val input = ssl.inputStream
                        val buffer = ByteArray(8192)
                        while (bytes < READ_LIMIT) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            bytes += count
                        }
                    }
                }
            }
        } catch (_: Exception) {
            if (tls == Step.SKIPPED && tcp == Step.OK) tls = Step.ERROR
        } finally {
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
        return SiteReport(site, host, classify(true, tcp, tls, read, bytes), spoofed, systemIps, dohIps, tcp, tls, bytes)
    }

    private inline fun step(block: () -> Unit): Step = try {
        block()
        Step.OK
    } catch (e: Exception) {
        stepOf(e)
    }

    private fun stepOf(error: Throwable): Step {
        var cause: Throwable? = error
        while (cause != null) {
            val message = cause.message.orEmpty().lowercase()
            when {
                cause is SocketTimeoutException || "timed out" in message || "timeout" in message -> return Step.TIMEOUT
                "reset" in message || "broken pipe" in message || "connection closed" in message ||
                    "unexpected end of stream" in message || "eof" in message -> return Step.RESET
                cause is ConnectException && "refused" in message -> return Step.REFUSED
            }
            cause = cause.cause?.takeIf { it !== cause }
        }
        return Step.ERROR
    }

    private val DOH_SERVERS = listOf(
        "https://1.1.1.1/dns-query?type=A&name=",
        "https://8.8.8.8/resolve?type=A&name=",
    )

    private fun resolveDoh(host: String): List<String> {
        for (server in DOH_SERVERS) {
            var connection: HttpURLConnection? = null
            try {
                connection = URL(server + URLEncoder.encode(host, "UTF-8")).openConnection() as HttpURLConnection
                connection.connectTimeout = TIMEOUT
                connection.readTimeout = TIMEOUT
                connection.setRequestProperty("Accept", "application/dns-json")
                if (connection.responseCode != 200) continue
                val body = connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                val ips = parseDohAnswer(body)
                if (ips.isNotEmpty()) return ips
            } catch (_: Exception) {
            } finally {
                connection?.disconnect()
            }
        }
        return emptyList()
    }
}
