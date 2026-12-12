package io.github.romanvht.byedpi.plus

import android.content.Context
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.plus.BlockDiagnostics.Verdict

/** Human readable report of [BlockDiagnostics] */
object BlockDiagnosticsText {
    fun verdict(context: Context, report: BlockDiagnostics.SiteReport): String = when (report.verdict) {
        Verdict.OK -> context.getString(R.string.diag_verdict_ok)
        Verdict.SNI_RESET -> context.getString(R.string.diag_verdict_sni_reset)
        Verdict.SNI_TIMEOUT -> context.getString(R.string.diag_verdict_sni_timeout)
        Verdict.FREEZE -> context.getString(R.string.diag_verdict_freeze, report.bytesRead / 1024)
        Verdict.TLS_ERROR -> context.getString(R.string.diag_verdict_tls_error)
        Verdict.IP_BLOCK -> context.getString(R.string.diag_verdict_ip_block)
        Verdict.NO_ADDRESS -> context.getString(R.string.diag_verdict_no_address)
    }

    fun describe(context: Context, reports: List<BlockDiagnostics.SiteReport>): String = buildString {
        for (report in reports) {
            append("• ").append(report.host).append(": ").append(verdict(context, report))
            if (report.dnsSpoofed) append("; ").append(context.getString(R.string.diag_dns_spoofed))
            append('\n')
        }
        val verdicts = reports.map { it.verdict }.toSet()
        val advice = buildList {
            if (reports.any { it.dnsSpoofed }) add(R.string.diag_advice_dns)
            if (Verdict.SNI_RESET in verdicts || Verdict.SNI_TIMEOUT in verdicts) add(R.string.diag_advice_sni)
            if (Verdict.FREEZE in verdicts) add(R.string.diag_advice_freeze)
            if (Verdict.TLS_ERROR in verdicts) add(R.string.diag_advice_tls)
            if (Verdict.IP_BLOCK in verdicts) add(R.string.diag_advice_ip)
            if (Verdict.OK in verdicts) add(R.string.diag_advice_ok)
        }
        if (advice.isNotEmpty()) {
            append('\n').append(context.getString(R.string.diag_advice_title)).append('\n')
            advice.forEach { append(context.getString(it)).append('\n') }
        }
        append('\n').append(context.getString(R.string.diag_note))
    }
}
