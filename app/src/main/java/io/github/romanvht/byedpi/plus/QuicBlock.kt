package io.github.romanvht.byedpi.plus

import android.content.Context
import android.content.SharedPreferences
import io.github.romanvht.byedpi.data.QuicServiceConfig
import io.github.romanvht.byedpi.utility.DomainListUtils
import io.github.romanvht.byedpi.utility.getStringNotNull

/** Builds the --quic-block option of the engine from settings */
object QuicBlock {
    const val PREF_MODE = "quic_block_mode"
    const val PREF_LISTS = "quic_block_lists"
    const val MODE_OFF = "off"
    const val MODE_LISTS = "lists"
    const val MODE_ALL = "all"

    fun domains(context: Context, prefs: SharedPreferences): List<String> {
        val selected = prefs.getStringSet(PREF_LISTS, emptySet()).orEmpty()
        if (selected.isEmpty()) return emptyList()
        return DomainListUtils.getLists(context)
            .filter { it.id in selected }
            .flatMap { it.domains }
            .mapNotNull { StrategyComposer.registrableDomain(it) }
            .distinct()
    }

    /** Keeps service identity for aggregate native counters instead of flattening all domains. */
    fun services(context: Context, prefs: SharedPreferences): List<QuicServiceConfig> {
        if (prefs.getStringNotNull(PREF_MODE, MODE_OFF) != MODE_LISTS) return emptyList()
        val selected = prefs.getStringSet(PREF_LISTS, emptySet()).orEmpty()
        if (selected.isEmpty()) return emptyList()
        return DomainListUtils.getLists(context).filter { it.id in selected }.mapNotNull { list ->
            val domains = list.domains.mapNotNull { StrategyComposer.registrableDomain(it) }.distinct()
            if (domains.isEmpty()) null else QuicServiceConfig(list.id, list.name, domains)
        }.take(64)
    }

    fun enabled(args: List<String>): Boolean =
        StrategyComposer.parse(StrategyComposer.render(args)).globals.any { it.key == 'k' }

    fun args(context: Context, prefs: SharedPreferences): List<String> =
        when (prefs.getStringNotNull(PREF_MODE, MODE_OFF)) {
            MODE_ALL -> listOf("--quic-block", "*")
            MODE_LISTS -> {
                val domains = domains(context, prefs)
                if (domains.isEmpty()) emptyList() else listOf("--quic-block", ":" + domains.joinToString(" "))
            }
            else -> emptyList()
        }

    /** Inserts the option right after the program name unless the command already has it */
    fun apply(context: Context, prefs: SharedPreferences, args: List<String>): List<String> {
        if (args.isEmpty()) return args
        val extra = try {
            args(context, prefs)
        } catch (_: Exception) {
            emptyList()
        }
        if (extra.isEmpty()) return args
        val present = StrategyComposer.parse(StrategyComposer.render(args)).globals.any { it.key == 'k' }
        if (present) return args
        return listOf(args.first()) + extra + args.drop(1)
    }
}
