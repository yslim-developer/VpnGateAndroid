package de.blinkt.openvpn.fragments

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import de.blinkt.openvpn.LaunchVPN
import de.blinkt.openvpn.R
import de.blinkt.openvpn.activities.DisconnectVPN
import de.blinkt.openvpn.core.ConnectionStatus
import de.blinkt.openvpn.core.OpenVPNService
import de.blinkt.openvpn.core.ProfileManager
import de.blinkt.openvpn.core.VpnStatus
import de.blinkt.openvpn.vpngate.VpnGateProfileConnector
import de.blinkt.openvpn.vpngate.VpnGateRepository
import de.blinkt.openvpn.vpngate.VpnGateServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale

class VpnGateFragment : Fragment(), VpnStatus.StateListener {
    private data class CountryOption(val label: String, val code: String) {
        override fun toString() = label
    }

    private var servers = emptyList<VpnGateServer>()
    private var displayed = emptyList<VpnGateServer>()
    private var refreshGeneration = 0
    private lateinit var countrySpinner: Spinner
    private lateinit var listView: ListView
    private lateinit var listAdapter: ArrayAdapter<VpnGateServer>
    private lateinit var updatedLabel: TextView
    private lateinit var statusLabel: TextView
    private lateinit var statusHint: TextView
    private lateinit var statusIcon: ImageView
    private lateinit var statusProgress: ProgressBar
    private lateinit var actionButton: Button

    /** Same state mapping as the profile list (PR #1), so both tabs show identical states. */
    private var connUi: ConnectionUi? = null
    private var progressDetail: String? = null
    // Profile started from this tab; failures before the service starts (VPN permission
    // denied) are never reported with a profile
    private var startedUuid: String? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
        inflater.inflate(R.layout.fragment_vpngate, container, false)

    override fun onViewCreated(view: View, state: Bundle?) {
        super.onViewCreated(view, state)
        countrySpinner = view.findViewById(R.id.vpngate_country)
        updatedLabel = view.findViewById(R.id.vpngate_updated)
        statusLabel = view.findViewById(R.id.vpngate_status)
        statusHint = view.findViewById(R.id.vpngate_status_hint)
        statusIcon = view.findViewById(R.id.vpngate_status_icon)
        statusProgress = view.findViewById(R.id.vpngate_status_progress)
        actionButton = view.findViewById(R.id.vpngate_disconnect)
        listView = view.findViewById(R.id.vpngate_list)
        listAdapter = object : ArrayAdapter<VpnGateServer>(requireContext(), R.layout.vpngate_server_item) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView ?: layoutInflater.inflate(R.layout.vpngate_server_item, parent, false)
                bindRow(row, getItem(position)!!)
                return row
            }
        }
        listView.adapter = listAdapter
        listView.setOnItemClickListener { _, _, position, _ -> onServerTapped(displayed[position]) }
        countrySpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = applyFilter()
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        view.findViewById<Button>(R.id.vpngate_refresh).setOnClickListener { refresh() }
        updateCountries()
        refresh()
    }

    override fun onResume() {
        super.onResume()
        VpnStatus.addStateListener(this)
        render()
    }

    override fun onPause() {
        VpnStatus.removeStateListener(this)
        super.onPause()
    }

    private fun refresh() {
        val generation = ++refreshGeneration
        updatedLabel.setText(R.string.vpngate_loading)
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val result = VpnGateRepository(requireContext()).refresh()
                if (generation != refreshGeneration) return@launch
                servers = result.servers.sortedWith(compareBy<VpnGateServer> { it.pingMs }.thenByDescending { it.speedBps })
                updateCountries()
                val time = DateFormat.getDateTimeInstance().format(Date(result.updatedAt))
                updatedLabel.text = getString(
                    if (result.fromCache) R.string.vpngate_cached else R.string.vpngate_updated,
                    time,
                    servers.size,
                )
            } catch (error: Exception) {
                if (generation == refreshGeneration) {
                    updatedLabel.text = getString(R.string.vpngate_load_error, error.localizedMessage ?: "unknown error")
                }
            }
        }
    }

    private fun updateCountries() {
        val oldSelection = (countrySpinner.selectedItem as? CountryOption)?.code ?: "!KR"
        val countries = servers.map { CountryOption("${it.countryName} (${it.countryCode})", it.countryCode) }
            .distinctBy { it.code }
            .sortedBy { it.label.lowercase(Locale.ROOT) }
        val options = listOf(
            CountryOption(getString(R.string.vpngate_outside_korea), "!KR"),
            CountryOption(getString(R.string.vpngate_all_countries), "*"),
        ) + countries
        countrySpinner.adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, options)
        countrySpinner.setSelection(options.indexOfFirst { it.code == oldSelection }.coerceAtLeast(0))
        applyFilter()
    }

    private fun applyFilter() {
        val selected = (countrySpinner.selectedItem as? CountryOption)?.code ?: "!KR"
        displayed = when (selected) {
            "!KR" -> servers.filter { it.countryCode != "KR" }
            "*" -> servers
            else -> servers.filter { it.countryCode == selected }
        }
        listAdapter.clear()
        listAdapter.addAll(displayed)
        listAdapter.notifyDataSetChanged()
    }

    private fun onServerTapped(server: VpnGateServer) {
        // Like the profile list: tapping the server in use cancels or disconnects it
        if (isActive(server) && VpnStatus.isVPNActive()) disconnect() else offerConnection(server)
    }

    private fun offerConnection(server: VpnGateServer) {
        val preferences = requireContext().getSharedPreferences("vpngate", Activity.MODE_PRIVATE)
        if (preferences.getBoolean("privacy_acknowledged", false)) {
            connect(server)
            return
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.vpngate_warning_title)
            .setMessage(R.string.vpngate_warning)
            .setPositiveButton(R.string.vpngate_connect) { _, _ ->
                preferences.edit().putBoolean("privacy_acknowledged", true).apply()
                connect(server)
            }
            .setNeutralButton(R.string.vpngate_policy) { _, _ ->
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.vpngate.net/en/about_abuse.aspx")))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun connect(server: VpnGateServer) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val profile = withContext(Dispatchers.Default) { VpnGateProfileConnector.toProfile(server) }
                val error = profile.checkProfile(requireContext())
                if (error != R.string.no_error_found) {
                    throw IllegalArgumentException(getString(error))
                }
                ProfileManager.setTemporaryProfile(requireContext(), profile)
                // New attempt: drop a sticky failure of the previous one
                startedUuid = profile.uuidString
                connUi = null
                progressDetail = null
                render()
                val intent = Intent(requireContext(), LaunchVPN::class.java).apply {
                    action = Intent.ACTION_MAIN
                    putExtra(LaunchVPN.EXTRA_KEY, profile.uuid.toString())
                    putExtra(OpenVPNService.EXTRA_START_REASON, "VPN Gate server list")
                }
                startActivity(intent)
            } catch (error: Exception) {
                Toast.makeText(
                    requireContext(),
                    getString(R.string.vpngate_profile_error, error.localizedMessage ?: "unknown error"),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun disconnect() = startActivity(Intent(requireContext(), DisconnectVPN::class.java))

    private val activeUuid: String?
        get() = if (VpnStatus.isVPNActive())
            VpnStatus.getLastConnectedVPNProfile() ?: startedUuid
        else
            startedUuid ?: VpnStatus.getLastConnectedVPNProfile()

    /** Country code and host name of the server in use, or null if it is not a VPN Gate profile. */
    private fun activeServerKey(): Pair<String, String>? {
        val uuid = activeUuid ?: return null
        // tries = 0: never block the UI thread waiting for a profile
        val name = ProfileManager.get(requireContext(), uuid, 0, 0)?.name
        return VpnGateProfileConnector.parseProfileName(name)
    }

    private fun isActive(server: VpnGateServer) =
        activeServerKey() == (server.countryCode to server.hostName)

    /** Current state, or the idle state when nothing was reported yet. */
    private fun currentUi() = connUi ?: ConnectionUi.from(null, ConnectionStatus.LEVEL_NOTCONNECTED)!!

    private fun bindRow(row: View, server: VpnGateServer) {
        row.findViewById<TextView>(R.id.vpngate_item_title).text =
            VpnGateProfileConnector.serverLabel(server.countryCode, server.countryName, server.hostName)
        row.findViewById<TextView>(R.id.vpngate_item_detail).text = getString(
            R.string.vpngate_server_detail,
            server.ipAddress,
            server.pingMs,
            server.speedBps / 1_000_000.0,
            server.sessions,
            server.loggingPolicy,
        )
        val icon = row.findViewById<ImageView>(R.id.vpngate_item_status_icon)
        val status = row.findViewById<TextView>(R.id.vpngate_item_status)
        val ui = currentUi()
        if (ui.kind != ConnectionUi.Kind.IDLE && isActive(server)) {
            val color = ColorStateList.valueOf(ContextCompat.getColor(requireContext(), ui.color))
            icon.setImageResource(ui.icon)
            icon.imageTintList = color
            icon.visibility = View.VISIBLE
            status.setText(ui.label)
            status.setTextColor(color)
            status.visibility = View.VISIBLE
        } else {
            icon.visibility = View.GONE
            status.visibility = View.GONE
        }
    }

    private fun render() {
        if (!isAdded || view == null) return
        val ui = currentUi()
        val key = activeServerKey()
        val server = key?.let { (code, host) ->
            val feedName = servers.firstOrNull { it.countryCode == code && it.hostName == host }?.countryName
            VpnGateProfileConnector.serverLabel(code, feedName, host)
        } ?: activeUuid?.let { ProfileManager.get(requireContext(), it, 0, 0)?.name }
        val color = ColorStateList.valueOf(ContextCompat.getColor(requireContext(), ui.color))

        statusIcon.setImageResource(ui.icon)
        statusIcon.imageTintList = color
        statusIcon.contentDescription = getString(ui.label)
        statusProgress.visibility = if (ui.showProgress) View.VISIBLE else View.GONE
        statusProgress.indeterminateTintList = color

        statusLabel.text = when {
            ui.kind == ConnectionUi.Kind.IDLE -> getString(R.string.vpngate_disconnected)
            server == null -> getString(ui.label)
            ui.kind == ConnectionUi.Kind.CONNECTING -> getString(R.string.vpngate_status_connecting, server)
            ui.kind == ConnectionUi.Kind.CONNECTED -> getString(R.string.vpngate_status_connected, server)
            else -> getString(R.string.vpngate_status_other, getString(ui.label), server)
        }
        statusLabel.setTextColor(color)

        val hint = when (ui.kind) {
            ConnectionUi.Kind.IDLE -> getString(R.string.vpngate_hint_pick)
            ConnectionUi.Kind.CONNECTING -> progressDetail
            ConnectionUi.Kind.WARNING ->
                if (ui.label == R.string.conn_no_reply) getString(R.string.vpngate_hint_no_reply) else null
            ConnectionUi.Kind.FAILED -> getString(
                when (ui.label) {
                    R.string.conn_failed_permission -> R.string.vpngate_hint_permission
                    R.string.conn_failed_password -> R.string.conn_hint_retry
                    else -> R.string.vpngate_hint_other_server
                }
            )
            else -> null
        }
        statusHint.text = hint
        statusHint.visibility = if (hint.isNullOrEmpty()) View.GONE else View.VISIBLE

        when (ui.kind) {
            ConnectionUi.Kind.CONNECTED, ConnectionUi.Kind.PAUSED -> setAction(R.string.vpngate_disconnect) { disconnect() }
            ConnectionUi.Kind.CONNECTING, ConnectionUi.Kind.WARNING -> setAction(R.string.vpngate_cancel) { disconnect() }
            ConnectionUi.Kind.FAILED -> setAction(R.string.vpngate_choose_other) { showOtherServers() }
            ConnectionUi.Kind.IDLE -> setAction(R.string.vpngate_disconnect, null)
        }
        listAdapter.notifyDataSetChanged()
    }

    private fun setAction(text: Int, action: (() -> Unit)?) {
        actionButton.setText(text)
        actionButton.isEnabled = action != null
        actionButton.setOnClickListener(action?.let { a -> View.OnClickListener { a() } })
    }

    /** Leads from a failure to the server list: scroll to the best server that is not the failed one. */
    private fun showOtherServers() {
        val target = displayed.indexOfFirst { !isActive(it) }.coerceAtLeast(0)
        listView.requestFocus()
        listView.setSelection(target)
    }

    override fun updateState(
        state: String?,
        logmessage: String?,
        localizedResId: Int,
        level: ConnectionStatus?,
        intent: Intent?,
    ) {
        val activity = activity ?: return
        activity.runOnUiThread {
            connUi = ConnectionUi.next(connUi, state, level)
            progressDetail = VpnStatus.getLastCleanLogMessage(activity)
            render()
        }
    }

    override fun setConnectedVPN(uuid: String?) {
        activity?.runOnUiThread { render() }
    }
}
