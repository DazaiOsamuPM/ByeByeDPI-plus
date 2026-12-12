package io.github.romanvht.byedpi.activities

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.ServicePlan
import io.github.romanvht.byedpi.databinding.ActivityPlusStatusBinding
import io.github.romanvht.byedpi.plus.DiagnosticJournal
import io.github.romanvht.byedpi.plus.NetworkProfiles
import io.github.romanvht.byedpi.plus.PlanCodec
import io.github.romanvht.byedpi.plus.QuicStatsStore
import io.github.romanvht.byedpi.plus.SelfHealing
import io.github.romanvht.byedpi.plus.ServicePlanStore
import io.github.romanvht.byedpi.plus.ServicePlanText
import io.github.romanvht.byedpi.utility.ClipboardUtils
import io.github.romanvht.byedpi.utility.getCmdArgs
import io.github.romanvht.byedpi.utility.getCmdEnable
import io.github.romanvht.byedpi.utility.getPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Local operational status and privacy-reduced diagnostics export. */
class PlusStatusActivity : BaseActivity() {
    private lateinit var binding: ActivityPlusStatusBinding
    private var currentPlan: ServicePlan? = null
    private var planActive = false
    private var busy = false
    private var refreshJob: Job? = null
    private val dateFormat: DateFormat by lazy { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }

    private data class Content(
        val plan: ServicePlan?,
        val active: Boolean,
        val events: List<DiagnosticJournal.Event>,
        val quic: QuicStatsStore.Snapshot?,
    )

    private val exportRegister = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) exportReport(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlusStatusBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setupToolbar()
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.plus_status_title)

        binding.checkNowButton.setOnClickListener {
            runAction({ SelfHealing.checkNow(applicationContext) }) { count ->
                getString(R.string.plus_action_checked, count)
            }
        }
        binding.rollbackButton.setOnClickListener {
            runAction({ SelfHealing.rollbackLatest(applicationContext) }) { count ->
                getString(R.string.plus_action_rollback_done, count)
            }
        }
        binding.resetButton.setOnClickListener { confirmReset() }
        binding.exportButton.setOnClickListener {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            exportRegister.launch("byedpi-plus-diagnostics-$stamp.txt")
        }
        binding.clearJournalButton.setOnClickListener { confirmClearJournal() }
        binding.sharePlanButton.setOnClickListener { sharePlan() }
        binding.importPlanButton.setOnClickListener { importPlan() }
        updateButtons()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun refresh() {
        refreshJob?.cancel()
        refreshJob = lifecycleScope.launch {
            val content = withContext(Dispatchers.IO) {
                val plan = ServicePlanStore.load(applicationContext)
                val prefs = getPreferences()
                Content(
                    plan = plan,
                    active = plan != null && prefs.getCmdEnable() &&
                        prefs.getCmdArgs().trim() == plan.command.trim(),
                    events = DiagnosticJournal.events(applicationContext),
                    quic = QuicStatsStore.load(applicationContext),
                )
            }
            currentPlan = content.plan
            planActive = content.active
            render(content)
            updateButtons()
        }
    }

    private fun render(content: Content) {
        binding.planSummary.text = when (val plan = content.plan) {
            null -> getString(R.string.plus_status_empty)
            else -> buildString {
                append(getString(R.string.plus_status_summary, networkName(plan.networkProfile), plan.services.size))
                if (!content.active) append("\n").append(getString(R.string.plus_status_inactive))
            }
        }
        renderServices(content.plan)
        renderQuic(content.quic)
        renderJournal(content.events)
    }

    private fun renderServices(plan: ServicePlan?) {
        binding.servicesContainer.removeAllViews()
        if (plan == null || plan.services.isEmpty()) {
            binding.servicesContainer.addView(bodyText(getString(R.string.plus_status_empty)))
            return
        }
        for (service in plan.services) {
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(8), 0, dp(12))
            }
            container.addView(bodyText(service.name.ifEmpty { service.id }, size = 18, bold = true))
            val command = service.currentCommand ?: getString(R.string.plus_service_common)
            val details = buildString {
                append(getString(R.string.plus_service_current, command))
                if (service.currentCommand != null) {
                    append('\n').append(getString(R.string.plus_service_score, service.currentScore,
                        service.current + 1, service.candidates.size,
                        (service.candidates.size - service.current - 1).coerceAtLeast(0)))
                } else {
                    append('\n').append(getString(R.string.plan_service_fallback, plan.fallbackScore))
                }
                val check = if (service.lastCheckAt == 0L) getString(R.string.plus_service_never)
                else getString(R.string.plus_service_check_result, formatTime(service.lastCheckAt),
                    service.lastCheckPassed, service.lastCheckTotal)
                append('\n').append(getString(R.string.plus_service_last_check, check))
                val switched = if (service.lastSwitchAt == 0L) getString(R.string.plus_service_no_switch)
                else formatTime(service.lastSwitchAt)
                append('\n').append(getString(R.string.plus_service_last_switch, switched))
                if (service.lastSwitchReason.isNotEmpty()) {
                    append('\n').append(getString(R.string.plus_switch_reason, switchReason(service.lastSwitchReason)))
                }
                if (service.switchingPaused) append('\n').append(getString(R.string.plus_switching_paused))
                if (service.id in plan.droppedServices) append('\n').append(getString(R.string.plus_service_dropped))
            }
            container.addView(bodyText(details).apply { setTextIsSelectable(true) })
            binding.servicesContainer.addView(container)
        }
    }

    private fun renderQuic(snapshot: QuicStatsStore.Snapshot?) {
        binding.quicServicesContainer.removeAllViews()
        if (snapshot == null) {
            binding.quicSummary.setText(R.string.plus_quic_empty)
            return
        }
        binding.quicSummary.text = getString(R.string.plus_quic_summary,
            snapshot.blockedTotal, snapshot.tcpFallbackTotal) + "\n" +
            getString(R.string.plus_quic_updated, formatTime(snapshot.updatedAt))
        for (service in snapshot.services.filter { it.blocked > 0 || it.tcpFallback > 0 }
            .sortedByDescending { it.blocked }) {
            binding.quicServicesContainer.addView(bodyText(getString(R.string.plus_quic_service,
                service.name.ifEmpty { service.id }, service.blocked, service.tcpFallback)))
        }
    }

    private fun renderJournal(events: List<DiagnosticJournal.Event>) {
        binding.journalContainer.removeAllViews()
        if (events.isEmpty()) {
            binding.journalContainer.addView(bodyText(getString(R.string.plus_journal_empty)))
            return
        }
        for (event in events.takeLast(40).asReversed()) {
            val value = buildString {
                append(formatTime(event.timestamp)).append(" • ").append(eventType(event.type))
                if (event.serviceName.isNotEmpty()) append('\n').append(event.serviceName)
                if (event.outcome.isNotEmpty()) append('\n').append(outcome(event.outcome))
                if (event.network.isNotEmpty()) append(" • ").append(networkName(event.network))
                eventDetail(event.detail)?.let { append(" • ").append(it) }
            }
            binding.journalContainer.addView(bodyText(value).apply { setPadding(0, dp(6), 0, dp(6)) })
        }
    }

    private fun runAction(
        action: suspend () -> SelfHealing.ActionOutcome,
        success: (Int) -> String,
    ) {
        if (busy) return
        busy = true
        binding.actionProgress.visibility = View.VISIBLE
        binding.actionStatus.setText(R.string.plus_action_in_progress)
        binding.actionStatus.visibility = View.VISIBLE
        updateButtons()
        lifecycleScope.launch {
            val result = try {
                action()
            } catch (_: Exception) {
                SelfHealing.ActionOutcome(SelfHealing.ActionStatus.FAILED)
            }
            val message = when (result.status) {
                SelfHealing.ActionStatus.SUCCESS -> success(result.count)
                SelfHealing.ActionStatus.NO_PLAN -> getString(R.string.plus_action_no_plan)
                SelfHealing.ActionStatus.NOT_RUNNING -> getString(R.string.plus_action_not_running)
                SelfHealing.ActionStatus.INACTIVE -> getString(R.string.plus_action_inactive)
                SelfHealing.ActionStatus.NO_CHANGES -> getString(R.string.plus_action_no_changes)
                SelfHealing.ActionStatus.BUSY -> getString(R.string.plus_action_busy)
                SelfHealing.ActionStatus.RESTART_NEEDED -> getString(R.string.plus_action_restart_needed)
                SelfHealing.ActionStatus.FAILED -> getString(R.string.plus_action_failed)
            }
            Toast.makeText(this@PlusStatusActivity, message, Toast.LENGTH_LONG).show()
            binding.actionStatus.text = message
            binding.actionProgress.visibility = View.GONE
            busy = false
            refresh()
        }
    }

    private fun updateButtons() {
        val hasActivePlan = currentPlan != null && planActive
        val hasPrevious = currentPlan?.services?.any {
            it.previousCurrent in it.candidates.indices && it.previousCurrent != it.current
        } == true
        binding.checkNowButton.isEnabled = !busy && hasActivePlan
        binding.rollbackButton.isEnabled = !busy && hasActivePlan && hasPrevious
        binding.resetButton.isEnabled = !busy && hasActivePlan
        binding.sharePlanButton.isEnabled = !busy && currentPlan != null
        binding.importPlanButton.isEnabled = !busy
    }

    /** Shares strategies and domains of the plan as text, without check history */
    private fun sharePlan() {
        val plan = currentPlan ?: return
        val text = PlanCodec.encode(plan)
        val intent = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.plan_title))
            .putExtra(Intent.EXTRA_TEXT, text)
        try {
            startActivity(Intent.createChooser(intent, getString(R.string.plan_share)))
        } catch (_: Exception) {
            ClipboardUtils.copy(this, text, "byedpi_plus_plan")
        }
    }

    /** Reads a shared plan from the clipboard and applies it after confirmation */
    private fun importPlan() {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        val plan = text?.let { PlanCodec.decode(it) }
        if (plan == null) {
            AlertDialog.Builder(this)
                .setTitle(R.string.plan_import)
                .setMessage(R.string.plan_import_invalid)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.plan_import_confirm)
            .setMessage(ServicePlanText.describe(this, plan))
            .setPositiveButton(R.string.plan_apply) { _, _ ->
                runAction({ SelfHealing.importPlan(applicationContext, plan) }) { getString(R.string.plan_import_done) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmReset() {
        AlertDialog.Builder(this)
            .setTitle(R.string.plus_reset)
            .setMessage(R.string.plus_reset_confirm)
            .setPositiveButton(R.string.plus_reset) { _, _ ->
                runAction({ SelfHealing.reset(applicationContext) }) { getString(R.string.plus_action_reset_done) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmClearJournal() {
        AlertDialog.Builder(this)
            .setTitle(R.string.plus_clear_journal)
            .setMessage(R.string.plus_clear_journal_confirm)
            .setPositiveButton(R.string.plus_clear_journal) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { DiagnosticJournal.clear(applicationContext) }
                    Toast.makeText(this@PlusStatusActivity, R.string.plus_journal_cleared, Toast.LENGTH_SHORT).show()
                    refresh()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun exportReport(uri: Uri) {
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                try {
                    val report = DiagnosticJournal.exportReport(applicationContext)
                    contentResolver.openOutputStream(uri, "wt")?.use {
                        it.write(report.toByteArray(Charsets.UTF_8))
                    } ?: return@withContext false
                    true
                } catch (_: Exception) {
                    false
                }
            }
            Toast.makeText(this@PlusStatusActivity,
                if (saved) R.string.plus_export_done else R.string.plus_export_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun bodyText(value: String, size: Int = 14, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun formatTime(value: Long): String =
        if (value <= 0L) getString(R.string.plus_service_never) else dateFormat.format(Date(value))

    private fun networkName(profile: String): String = getString(when (profile) {
        NetworkProfiles.WIFI -> R.string.plus_network_wifi
        NetworkProfiles.MOBILE -> R.string.plus_network_mobile
        NetworkProfiles.OTHER -> R.string.plus_network_other
        else -> R.string.plus_network_unknown
    })

    private fun switchReason(reason: String): String {
        val label = when (reason) {
            "health_check_failed" -> R.string.plus_reason_health_check_failed
            "manual_rollback" -> R.string.plus_reason_manual_rollback
            "rollback_worse" -> R.string.plus_reason_rollback_worse
            "rollback_failed" -> R.string.plus_reason_rollback_failed
            else -> return reason
        }
        return getString(label)
    }

    private fun eventType(type: String): String {
        val label = when (type) {
            "check" -> R.string.plus_event_check
            "manual_check" -> R.string.plus_event_manual_check
            "verification" -> R.string.plus_event_verification
            "switch" -> R.string.plus_event_switch
            "rollback" -> R.string.plus_event_rollback
            "reset" -> R.string.plus_event_reset
            "network" -> R.string.plus_event_network
            "retest" -> R.string.plus_event_retest
            "self_heal" -> R.string.plus_event_self_heal
            "import" -> R.string.plus_event_import
            else -> return type
        }
        return getString(label)
    }

    private fun outcome(value: String): String {
        val label = when (value) {
            "passed" -> R.string.plus_outcome_passed
            "failed" -> R.string.plus_outcome_failed
            "unavailable" -> R.string.plus_outcome_unavailable
            "next_strategy" -> R.string.plus_outcome_next_strategy
            "automatic" -> R.string.plus_outcome_automatic
            "manual" -> R.string.plus_outcome_manual
            "profile_applied" -> R.string.plus_outcome_profile_applied
            "profile_missing" -> R.string.plus_outcome_profile_missing
            "plan_applied" -> R.string.plus_outcome_plan_applied
            "best_strategies" -> R.string.plus_outcome_best_strategies
            "paused" -> R.string.plus_outcome_paused
            "retest" -> R.string.plus_outcome_retest
            "discarded" -> R.string.plus_outcome_discarded
            else -> return value
        }
        return getString(label)
    }

    private fun eventDetail(detail: String): String? {
        val check = Regex("passed_(\\d+)_of_(\\d+)").matchEntire(detail)
        if (check != null) return "${check.groupValues[1]}/${check.groupValues[2]}"
        return when (detail) {
            "health_check_failed" -> getString(R.string.plus_reason_health_check_failed)
            "rollback_worse" -> getString(R.string.plus_reason_rollback_worse)
            "rollback_failed" -> getString(R.string.plus_reason_rollback_failed)
            "previous_strategy" -> getString(R.string.plus_reason_manual_rollback)
            else -> detail.takeIf { it.matches(Regex("[a-z0-9_.:=\\-]+")) }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
