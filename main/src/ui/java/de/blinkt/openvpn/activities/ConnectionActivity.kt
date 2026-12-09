/*
 * Copyright (c) 2012-2026 Arne Schwabe
 * Distributed under the GNU GPL v2 with additional terms. For full terms see the file doc/LICENSE.txt
 */
package de.blinkt.openvpn.activities

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Button
import android.widget.Chronometer
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import de.blinkt.openvpn.LaunchVPN
import de.blinkt.openvpn.R
import de.blinkt.openvpn.core.ConnectionStatus
import de.blinkt.openvpn.core.OpenVPNService
import de.blinkt.openvpn.core.VpnStatus
import de.blinkt.openvpn.fragments.ConnectionUi
import de.blinkt.openvpn.fragments.ConnectionUi.Kind
import de.blinkt.openvpn.vpngate.VpnGateProfileConnector
import de.blinkt.openvpn.vpngate.VpnGateServer

/**
 * Icon-first connection screen (one power button) shown instead of the log window when
 * connecting to a VPN Gate server. State mapping comes from [ConnectionUi]; the log stays one tap away.
 */
class ConnectionActivity : BaseActivity(), VpnStatus.StateListener, VpnStatus.ByteCountListener {
    private lateinit var uuid: String
    private var ui = CONNECTING
    private var state: String? = null
    // ponytail: counted from when this screen saw CONNECTED; resets if the activity is recreated
    private var connectedSince = 0L
    private var replaying = false

    private val power by lazy { findViewById<View>(R.id.conn_power) }
    private val halo by lazy { findViewById<View>(R.id.conn_halo) }
    private val chronometer by lazy { findViewById<Chronometer>(R.id.conn_time) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val view = layoutInflater.inflate(R.layout.activity_connection, null)
        setContentView(view)
        setUpEdgeEdgeInsetsListener(view, R.id.root_linear_layout)
        uuid = intent.getStringExtra(LaunchVPN.EXTRA_KEY) ?: return finish()

        val code = intent.getStringExtra(EXTRA_COUNTRY_CODE).orEmpty()
        val host = intent.getStringExtra(EXTRA_HOST).orEmpty()
        findViewById<TextView>(R.id.conn_badge).text = code
        findViewById<TextView>(R.id.conn_server).text =
            VpnGateProfileConnector.serverLabel(code, intent.getStringExtra(EXTRA_COUNTRY_NAME), host)
        findViewById<TextView>(R.id.conn_ping).text =
            getString(R.string.conn_screen_ping, intent.getIntExtra(EXTRA_PING, 0))

        power.setOnClickListener { onPower() }
        // Announce the power ring as a button
        ViewCompat.setAccessibilityDelegate(power, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Button::class.java.name
            }
        })
        findViewById<View>(R.id.conn_try_again).setOnClickListener { connect() }
        findViewById<View>(R.id.conn_other_server).setOnClickListener { showServerList() }
        findViewById<View>(R.id.conn_change).setOnClickListener { showServerList() }
        findViewById<View>(R.id.conn_show_log).setOnClickListener {
            startActivity(Intent(this, LogWindow::class.java))
        }
        // Listen for the whole lifetime so the connected time keeps counting in background.
        // The replayed last state may be "not connected" from before this attempt started: skip it.
        replaying = savedInstanceState == null
        VpnStatus.addStateListener(this)
        replaying = false
        render()
    }

    override fun onDestroy() {
        VpnStatus.removeStateListener(this)
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        VpnStatus.addByteCountListener(this)
    }

    override fun onStop() {
        VpnStatus.removeByteCountListener(this)
        super.onStop()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.connection_menu, menu)
        return super.onCreateOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.conn_settings) {
            startActivity(Intent(this, MainActivity::class.java).putExtra("PAGE", "settings"))
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun onPower() = when (ui.kind) {
        Kind.IDLE, Kind.FAILED -> connect()
        else -> startActivity(Intent(this, DisconnectVPN::class.java))
    }

    private fun connect() {
        // New attempt: drop a sticky failure of the previous one
        ui = CONNECTING
        state = null
        render()
        startActivity(launchIntent(this, uuid))
    }

    private fun showServerList() {
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        finish()
    }

    override fun updateState(state: String?, logmessage: String?, localizedResId: Int, level: ConnectionStatus?, intent: Intent?) {
        runOnUiThread {
            val next = ConnectionUi.next(ui, state, level)
            if (replaying && next.kind == Kind.IDLE) return@runOnUiThread
            ui = next
            this.state = state
            render()
        }
    }

    override fun setConnectedVPN(uuid: String?) = Unit

    override fun updateByteCount(`in`: Long, out: Long, diffIn: Long, diffOut: Long) {
        runOnUiThread {
            findViewById<TextView>(R.id.conn_received).text = OpenVPNService.humanReadableByteCount(`in`, false, resources)
            findViewById<TextView>(R.id.conn_sent).text = OpenVPNService.humanReadableByteCount(out, false, resources)
        }
    }

    private fun render() {
        val (ring, haloColor) = when (ui.kind) {
            Kind.CONNECTING -> R.color.conn_screen_connecting to R.color.conn_screen_halo_connecting
            Kind.CONNECTED -> R.color.conn_screen_connected to R.color.conn_screen_halo_connected
            Kind.FAILED, Kind.WARNING -> R.color.conn_screen_failed to R.color.conn_screen_halo_failed
            Kind.IDLE, Kind.PAUSED -> R.color.conn_screen_idle to R.color.conn_screen_halo_idle
        }.let { (r, h) -> ContextCompat.getColor(this, r) to ContextCompat.getColor(this, h) }
        val ringTint = ColorStateList.valueOf(ring)

        halo.backgroundTintList = ColorStateList.valueOf(haloColor)
        findViewById<View>(R.id.conn_badge).backgroundTintList = ColorStateList.valueOf(haloColor)
        power.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(ContextCompat.getColor(this@ConnectionActivity, R.color.conn_screen_surface))
            setStroke((8 * resources.displayMetrics.density).toInt(), ring)
        }
        findViewById<ImageView>(R.id.conn_power_icon).imageTintList = ringTint
        val action = getString(
            when (ui.kind) {
                Kind.IDLE -> R.string.conn_screen_connect
                Kind.FAILED -> R.string.conn_screen_retry
                Kind.CONNECTING, Kind.WARNING -> R.string.conn_screen_cancel
                Kind.CONNECTED, Kind.PAUSED -> R.string.conn_screen_disconnect
            }
        )
        findViewById<TextView>(R.id.conn_power_label).apply { text = action; setTextColor(ring) }
        power.contentDescription = action

        findViewById<ImageView>(R.id.conn_state_icon).apply {
            setImageResource(ui.icon)
            imageTintList = ringTint
            visibility = if (ui.showProgress) View.GONE else View.VISIBLE
        }
        findViewById<ProgressBar>(R.id.conn_state_progress).apply {
            indeterminateTintList = ringTint
            visibility = if (ui.showProgress) View.VISIBLE else View.GONE
        }
        findViewById<TextView>(R.id.conn_title).apply {
            text = getString(if (ui.kind == Kind.CONNECTED) R.string.conn_screen_protected else ui.label)
            setTextColor(ring)
        }
        val desc = when (ui.kind) {
            Kind.IDLE -> getString(R.string.conn_screen_idle_desc)
            Kind.CONNECTING -> {
                val step = ConnectionUi.step(state)
                val stepText = listOf(R.string.conn_screen_step_1, R.string.conn_screen_step_2, R.string.conn_screen_step_3)[step - 1]
                getString(R.string.conn_screen_step, getString(stepText), step)
            }
            Kind.CONNECTED -> getString(R.string.vpngate_status_connected, findViewById<TextView>(R.id.conn_server).text)
            Kind.WARNING -> if (ui.label == R.string.conn_no_reply) getString(R.string.vpngate_hint_no_reply) else null
            Kind.FAILED -> getString(
                when (ui.label) {
                    R.string.conn_failed_timeout -> R.string.conn_screen_fail_timeout
                    R.string.conn_failed_permission -> R.string.conn_screen_fail_permission
                    R.string.conn_failed_password -> R.string.conn_hint_retry
                    else -> R.string.conn_screen_fail_generic
                }
            )
            Kind.PAUSED -> getString(R.string.conn_hint_disconnect)
        }
        findViewById<TextView>(R.id.conn_desc).apply {
            text = desc
            visibility = if (desc == null) View.GONE else View.VISIBLE
        }

        findViewById<View>(R.id.conn_fail_actions).visibility = if (ui.kind == Kind.FAILED) View.VISIBLE else View.GONE
        val connected = ui.kind == Kind.CONNECTED || ui.kind == Kind.PAUSED
        findViewById<View>(R.id.conn_stats).visibility = if (connected) View.VISIBLE else View.GONE
        if (connected && connectedSince == 0L) {
            connectedSince = SystemClock.elapsedRealtime()
            chronometer.base = connectedSince
            chronometer.start()
        } else if (!connected && connectedSince != 0L) {
            connectedSince = 0L
            chronometer.stop()
        }
    }

    companion object {
        private val CONNECTING = ConnectionUi.from(null, ConnectionStatus.LEVEL_START)!!
        private const val EXTRA_COUNTRY_CODE = "de.blinkt.openvpn.vpngate.countryCode"
        private const val EXTRA_COUNTRY_NAME = "de.blinkt.openvpn.vpngate.countryName"
        private const val EXTRA_HOST = "de.blinkt.openvpn.vpngate.host"
        private const val EXTRA_PING = "de.blinkt.openvpn.vpngate.ping"

        /** Starts the profile without opening the log window: this screen shows the progress. */
        fun launchIntent(context: Context, uuid: String) = Intent(context, LaunchVPN::class.java).apply {
            action = Intent.ACTION_MAIN
            putExtra(LaunchVPN.EXTRA_KEY, uuid)
            putExtra(LaunchVPN.EXTRA_HIDELOG, true)
            putExtra(OpenVPNService.EXTRA_START_REASON, "VPN Gate server list")
        }

        fun intent(context: Context, server: VpnGateServer, uuid: String) =
            Intent(context, ConnectionActivity::class.java).apply {
                putExtra(LaunchVPN.EXTRA_KEY, uuid)
                putExtra(EXTRA_COUNTRY_CODE, server.countryCode)
                putExtra(EXTRA_COUNTRY_NAME, server.countryName)
                putExtra(EXTRA_HOST, server.hostName)
                putExtra(EXTRA_PING, server.pingMs)
            }
    }
}
