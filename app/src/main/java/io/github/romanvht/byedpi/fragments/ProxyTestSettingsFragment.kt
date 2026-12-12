package io.github.romanvht.byedpi.fragments

import android.content.SharedPreferences
import android.os.Bundle
import android.text.format.DateUtils
import android.widget.Toast
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.preference.*
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.plus.StrategySubscription
import io.github.romanvht.byedpi.utility.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ProxyTestSettingsFragment : PreferenceFragmentCompat() {

    private val preferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            updatePreferences()
        }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.proxy_test_settings, rootKey)

        setupNumberSummary("byedpi_proxytest_delay", R.string.proxytest_delay_desc)
        setupNumberSummary("byedpi_proxytest_requests", R.string.proxytest_requests_desc)
        setupNumberSummary("byedpi_proxytest_limit", R.string.proxytest_limit_desc)
        setupNumberSummary("byedpi_proxytest_timeout", R.string.proxytest_timeout_desc)

        setEditTestPreferenceListenerInt("byedpi_proxytest_delay", 0, 10)
        setEditTestPreferenceListenerInt("byedpi_proxytest_requests", 1, 20)
        setEditTestPreferenceListenerInt("byedpi_proxytest_timeout", 1, 15)
        setEditTestPreferenceListenerInt("byedpi_proxytest_limit", 1, 50)

        setEditTestPreferenceListenerDomain("byedpi_proxytest_sni")

        findPreferenceNotNull<EditTextPreference>(StrategySubscription.PREF_URL)
            .setOnPreferenceChangeListener { _, value ->
                val url = (value as String).trim()
                (url.isEmpty() || StrategySubscription.isValidUrl(url)).also { valid ->
                    if (!valid) Toast.makeText(requireContext(), R.string.test_list_url_invalid, Toast.LENGTH_SHORT).show()
                }
            }
        findPreferenceNotNull<Preference>("byedpi_proxytest_list_update")
            .setOnPreferenceClickListener {
                updateStrategyList()
                true
            }

        updatePreferences()
    }

    private var updatingList = false

    /** Downloads the strategy list and makes it the user list of the strategy test */
    private fun updateStrategyList() {
        val prefs = sharedPreferences ?: return
        val url = prefs.getString(StrategySubscription.PREF_URL, null)?.trim().orEmpty()
        if (!StrategySubscription.isValidUrl(url)) {
            Toast.makeText(requireContext(), R.string.test_list_url_invalid, Toast.LENGTH_SHORT).show()
            return
        }
        if (updatingList) return
        updatingList = true
        Toast.makeText(requireContext(), R.string.test_list_updating, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            try {
                val strategies = withContext(Dispatchers.IO) { StrategySubscription.download(url) }
                prefs.edit {
                    putString("byedpi_proxytest_commands", strategies.joinToString("\n"))
                    putBoolean("byedpi_proxytest_usercommands", true)
                    putLong(StrategySubscription.PREF_UPDATED, System.currentTimeMillis())
                }
                findPreference<EditTextPreference>("byedpi_proxytest_commands")?.text = strategies.joinToString("\n")
                findPreference<SwitchPreference>("byedpi_proxytest_usercommands")?.isChecked = true
                Toast.makeText(requireContext(), getString(R.string.test_list_updated, strategies.size), Toast.LENGTH_LONG).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = e.message ?: e.javaClass.simpleName
                context?.let { Toast.makeText(it, getString(R.string.test_list_update_failed, reason), Toast.LENGTH_LONG).show() }
            } finally {
                updatingList = false
                if (isAdded) updatePreferences()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updatePreferences()
        sharedPreferences?.registerOnSharedPreferenceChangeListener(preferenceListener)
    }

    override fun onPause() {
        super.onPause()
        sharedPreferences?.unregisterOnSharedPreferenceChangeListener(preferenceListener)
    }

    private fun updatePreferences() {
        val switchUserCommands = findPreferenceNotNull<SwitchPreference>("byedpi_proxytest_usercommands")
        val textUserCommands = findPreferenceNotNull<EditTextPreference>("byedpi_proxytest_commands")
        val manageDomainLists = findPreferenceNotNull<Preference>("manage_domain_lists")
        val activeLists = DomainListUtils.getLists(requireContext()).filter { it.isActive }

        manageDomainLists.summary = if (activeLists.isEmpty()) {
            getString(R.string.domain_lists_summary)
        } else {
            activeLists.joinToString(", ") { it.name }
        }

        textUserCommands.isEnabled = switchUserCommands.isChecked

        val updated = sharedPreferences?.getLong(StrategySubscription.PREF_UPDATED, 0L) ?: 0L
        findPreferenceNotNull<Preference>("byedpi_proxytest_list_update").summary = if (updated > 0) {
            getString(R.string.test_list_last_update, DateUtils.getRelativeTimeSpanString(updated))
        } else {
            getString(R.string.test_list_update_summary)
        }
    }

    private fun setupNumberSummary(key: String, descriptionResId: Int) {
        val pref = findPreference<EditTextPreference>(key) ?: return

        pref.summaryProvider = Preference.SummaryProvider<EditTextPreference> { p ->
            val value = p.text ?: "—"
            val description = getString(descriptionResId)
            "$value - $description"
        }
    }
}