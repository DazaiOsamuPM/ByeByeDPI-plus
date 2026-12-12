package io.github.romanvht.byedpi.plus

import android.content.Context
import android.util.AtomicFile
import com.google.gson.Gson
import java.io.File
import java.io.FileNotFoundException

/** Aggregate-only QUIC counters shared from the native process. No addresses or payload are persisted. */
object QuicStatsStore {
    private const val FILE_NAME = "plus_quic_stats.json"
    private val gson = Gson()
    private val lock = Any()

    data class Service(
        val id: String = "",
        val name: String = "",
        val blocked: Long = 0L,
        val tcpFallback: Long = 0L,
    )

    data class Snapshot(
        val updatedAt: Long = 0L,
        val blockedTotal: Long = 0L,
        val tcpFallbackTotal: Long = 0L,
        val services: List<Service> = emptyList(),
    )

    fun load(context: Context): Snapshot? = synchronized(lock) {
        try {
            val text = file(context).readFully().toString(Charsets.UTF_8)
            sanitize(gson.fromJson(text, Snapshot::class.java))
        } catch (_: FileNotFoundException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    fun save(context: Context, snapshot: Snapshot) = synchronized(lock) {
        val safe = sanitize(snapshot) ?: return@synchronized
        val target = file(context)
        val output = target.startWrite()
        try {
            output.write(gson.toJson(safe).toByteArray(Charsets.UTF_8))
            target.finishWrite(output)
        } catch (e: Exception) {
            target.failWrite(output)
            throw e
        }
    }

    fun clear(context: Context) = synchronized(lock) { file(context).delete() }

    private fun file(context: Context) = AtomicFile(File(context.applicationContext.filesDir, FILE_NAME))

    @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON", "UNNECESSARY_SAFE_CALL")
    private fun sanitize(snapshot: Snapshot?): Snapshot? {
        if (snapshot == null) return null
        return Snapshot(
            updatedAt = snapshot.updatedAt.coerceAtLeast(0L),
            blockedTotal = snapshot.blockedTotal.coerceAtLeast(0L),
            tcpFallbackTotal = snapshot.tcpFallbackTotal.coerceAtLeast(0L),
            services = (snapshot.services ?: emptyList()).filterNotNull().take(64).map { service ->
                Service(
                    id = service.id.orEmpty().filter { !it.isISOControl() }.take(64),
                    name = service.name.orEmpty().filter { !it.isISOControl() }.take(80),
                    blocked = service.blocked.coerceAtLeast(0L),
                    tcpFallback = service.tcpFallback.coerceAtLeast(0L),
                )
            },
        )
    }
}
