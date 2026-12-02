package io.github.romanvht.byedpi.plus

import io.github.romanvht.byedpi.data.ServiceChoice
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

data class ServiceHealthResult(
    val serviceId: String,
    val serviceName: String,
    val passed: Int,
    val total: Int,
) {
    val successful: Boolean get() = passed > 0
}

/** Blocking SOCKS probes with bounded parallelism. Callers must use Dispatchers.IO. */
internal class ServiceHealthChecker(host: String, private val port: Int) {
    companion object {
        private const val PROBE_TIMEOUT = 10_000
        private const val PROBE_LIMIT = 64L * 1024
        private const val MAX_PARALLEL_PROBES = 4
    }

    private val host = when (host) {
        "0.0.0.0" -> "127.0.0.1"
        "::", "[::]" -> "::1"
        else -> host
    }

    private val probeSlots = Semaphore(MAX_PARALLEL_PROBES)

    suspend fun check(service: ServiceChoice): ServiceHealthResult = coroutineScope {
        val canaries = service.canaries.distinct().take(ServicePlanner.MAX_CANARIES)
        val passed = canaries.map { site ->
            async { probeSlots.withPermit { probe(site) } }
        }.awaitAll().count { it }
        ServiceHealthResult(service.id, service.name, passed, canaries.size)
    }

    suspend fun check(services: List<ServiceChoice>): List<ServiceHealthResult> = coroutineScope {
        services.map { async { check(it) } }.awaitAll()
    }

    /** Reads up to 64 KiB, which also catches a connection freezing after the first TLS records. */
    private fun probe(site: String): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(if (site.startsWith("http://") || site.startsWith("https://")) site else "https://$site")
            connection = url.openConnection(Proxy(Proxy.Type.SOCKS, InetSocketAddress(host, port))) as HttpURLConnection
            connection.connectTimeout = PROBE_TIMEOUT
            connection.readTimeout = PROBE_TIMEOUT
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("Connection", "close")
            val code = connection.responseCode
            val declared = connection.contentLength.toLong()
            val limit = if (declared in 1..PROBE_LIMIT) declared else PROBE_LIMIT
            var read = 0L
            val stream = if (code in 200..399) connection.inputStream else connection.errorStream
            stream?.use { input ->
                val buffer = ByteArray(8192)
                while (read < limit) {
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), limit - read).toInt())
                    if (count < 0) break
                    read += count
                }
            }
            code > 0 && (declared <= 0 || read >= limit)
        } catch (_: Exception) {
            false
        } finally {
            connection?.disconnect()
        }
    }
}
