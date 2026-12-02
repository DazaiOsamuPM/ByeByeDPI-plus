package io.github.romanvht.byedpi.plus

import android.content.Context
import android.os.Build
import android.util.AtomicFile
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import io.github.romanvht.byedpi.BuildConfig
import java.io.File
import java.io.FileNotFoundException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Local-only operational history. Arbitrary URLs, commands and device identifiers are never stored. */
object DiagnosticJournal {
    private const val FILE_NAME = "plus_diagnostics.json"
    private const val MAX_EVENTS = 500
    private const val EXPORT_EVENTS = 200
    private val gson = Gson()
    private val lock = Any()

    data class Event(
        val timestamp: Long = 0L,
        val type: String = "",
        val serviceId: String = "",
        val serviceName: String = "",
        val network: String = "",
        val outcome: String = "",
        val detail: String = "",
    )

    fun record(
        context: Context,
        type: String,
        serviceId: String = "",
        serviceName: String = "",
        network: String = "",
        outcome: String = "",
        detail: String = "",
        timestamp: Long = System.currentTimeMillis(),
    ) = synchronized(lock) {
        val event = Event(
            timestamp = timestamp,
            type = safe(type, 32),
            serviceId = safe(serviceId, 64),
            serviceName = safe(serviceName, 80),
            network = safe(network, 24),
            outcome = safe(outcome, 32),
            detail = safe(detail, 64),
        )
        val events = read(context).toMutableList()
        events += event
        write(context, events.takeLast(MAX_EVENTS))
    }

    fun events(context: Context): List<Event> = synchronized(lock) { read(context) }

    fun clear(context: Context) = synchronized(lock) { file(context).delete() }

    /** A deliberately reduced report: no device model, IP/SSID, app list, commands or canary URLs. */
    fun exportReport(context: Context): String {
        val events = events(context).takeLast(EXPORT_EVENTS)
        val quic = QuicStatsStore.load(context)
        val builtInIds = context.assets.list("").orEmpty()
            .filter { it.startsWith("proxytest_") && it.endsWith(".sites") }
            .map { it.removePrefix("proxytest_").removeSuffix(".sites") }
            .toSet()
        return buildString {
            appendLine("ByeByeDPI+ sanitized diagnostics")
            appendLine("Generated: ${timestamp(System.currentTimeMillis())}")
            appendLine("App: ${BuildConfig.VERSION_NAME}")
            appendLine("Android API: ${Build.VERSION.SDK_INT}")
            appendLine("Excluded: device model, IP addresses, SSID, app list, strategy commands, canary URLs")
            if (quic != null) {
                appendLine("QUIC blocked datagrams: ${quic.blockedTotal}")
                appendLine("QUIC confirmed TCP fallbacks: ${quic.tcpFallbackTotal}")
                for (service in quic.services) {
                    if (service.blocked == 0L && service.tcpFallback == 0L) continue
                    val id = if (service.id in builtInIds) service.id else "custom"
                    appendLine("QUIC service=$id blocked=${service.blocked} tcp_fallback=${service.tcpFallback}")
                }
            }
            appendLine()
            appendLine("Events: ${events.size}")
            for (event in events) {
                val service = when {
                    event.serviceId.isEmpty() -> "-"
                    event.serviceId in builtInIds -> event.serviceId
                    else -> "custom"
                }
                append(timestamp(event.timestamp))
                append(' ').append(event.type.ifEmpty { "event" })
                append(" network=").append(event.network.ifEmpty { "unknown" })
                append(" service=").append(service)
                if (event.outcome.isNotEmpty()) append(" outcome=").append(event.outcome)
                if (event.detail.matches(Regex("[a-z0-9_.:=\\-]+"))) {
                    append(" detail=").append(event.detail)
                }
                appendLine()
            }
        }
    }

    private fun file(context: Context) = AtomicFile(File(context.applicationContext.filesDir, FILE_NAME))

    private fun read(context: Context): List<Event> {
        return try {
            val type = object : TypeToken<List<Event>>() {}.type
            val events: List<Event>? = gson.fromJson(file(context).readFully().toString(Charsets.UTF_8), type)
            events.orEmpty().filterNotNull().map {
                it.copy(
                    type = safe(it.type, 32),
                    serviceId = safe(it.serviceId, 64),
                    serviceName = safe(it.serviceName, 80),
                    network = safe(it.network, 24),
                    outcome = safe(it.outcome, 32),
                    detail = safe(it.detail, 64),
                )
            }
        } catch (_: FileNotFoundException) {
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun write(context: Context, events: List<Event>) {
        val target = file(context)
        val output = target.startWrite()
        try {
            output.write(gson.toJson(events).toByteArray(Charsets.UTF_8))
            target.finishWrite(output)
        } catch (e: Exception) {
            target.failWrite(output)
            throw e
        }
    }

    private fun safe(value: String?, max: Int): String =
        value.orEmpty().filter { !it.isISOControl() }.take(max)

    private fun timestamp(value: Long): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US)
        .format(Date(value))
}
