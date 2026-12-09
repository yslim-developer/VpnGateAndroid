/*
 * Copyright (c) 2012-2026 Arne Schwabe
 * Distributed under the GNU GPL v2 with additional terms. For full terms see the file doc/LICENSE.txt
 */
package de.blinkt.openvpn.fragments

import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import de.blinkt.openvpn.R
import de.blinkt.openvpn.core.ConnectionStatus

/**
 * Maps the raw OpenVPN state (state name + [ConnectionStatus]) to what the profile list shows:
 * icon, colour, a short label and a hint telling the user what to do next.
 * Icon and label differ for every kind so colour is never the only signal.
 */
data class ConnectionUi(
    val kind: Kind,
    @DrawableRes val icon: Int,
    @ColorRes val color: Int,
    @StringRes val label: Int,
    @StringRes val hint: Int?
) {
    enum class Kind { IDLE, CONNECTING, CONNECTED, WARNING, FAILED, PAUSED }

    /** Still trying to connect: show a spinner, tapping the row cancels. */
    val showProgress: Boolean get() = kind == Kind.CONNECTING || kind == Kind.WARNING

    companion object {
        private val IDLE = ConnectionUi(
            Kind.IDLE, R.drawable.ic_stat_vpn_offline, R.color.conn_idle,
            R.string.conn_disconnected, null
        )

        /**
         * UI for a new state update. A failure stays visible when the process exits right after
         * it (NOPROCESS/EXITING follow AUTH_FAILED etc.) until a new attempt starts.
         * States we cannot classify keep the previous UI.
         */
        @JvmStatic
        fun next(prev: ConnectionUi?, state: String?, level: ConnectionStatus?): ConnectionUi {
            val ui = from(state, level) ?: return prev ?: IDLE
            return if (ui.kind == Kind.IDLE && prev?.kind == Kind.FAILED) prev else ui
        }

        @JvmStatic
        fun from(state: String?, level: ConnectionStatus?): ConnectionUi? = when {
            // OpenVPN 3 reports these as events with UNKNOWN_LEVEL
            level == ConnectionStatus.LEVEL_AUTH_FAILED || state == "AUTH_FAILED" ->
                failed(R.string.conn_failed_auth, R.string.conn_hint_auth)

            state == "CONNECTION_TIMEOUT" ->
                failed(R.string.conn_failed_timeout, R.string.conn_hint_other_server)

            state == "CERT_VERIFY_FAIL" || state == "TLS_VERSION_MIN" || state == "TRANSPORT_ERROR" ->
                failed(R.string.conn_failed_generic, R.string.conn_hint_other_server)

            state == "USER_VPN_PERMISSION_CANCELLED" ->
                failed(R.string.conn_failed_permission, R.string.conn_hint_permission)

            state == "USER_VPN_PASSWORD_CANCELLED" ->
                failed(R.string.conn_failed_password, R.string.conn_hint_retry)

            // OpenVPN 2 holds between attempts when the server did not answer
            state == "CONNECTRETRY" -> ConnectionUi(
                Kind.WARNING, R.drawable.ic_baseline_warning_24, R.color.conn_warning,
                R.string.conn_no_reply, R.string.conn_hint_no_reply
            )

            level == ConnectionStatus.LEVEL_NONETWORK -> ConnectionUi(
                Kind.WARNING, R.drawable.ic_baseline_warning_24, R.color.conn_warning,
                R.string.conn_no_network, R.string.conn_hint_cancel
            )

            level == ConnectionStatus.LEVEL_CONNECTED -> ConnectionUi(
                Kind.CONNECTED, R.drawable.ic_baseline_check_24, R.color.conn_connected,
                R.string.state_connected, R.string.conn_hint_disconnect
            )

            level == ConnectionStatus.LEVEL_VPNPAUSED -> ConnectionUi(
                Kind.PAUSED, R.drawable.ic_baseline_pause_24, R.color.conn_idle,
                R.string.conn_paused, R.string.conn_hint_disconnect
            )

            level == ConnectionStatus.LEVEL_START ||
                    level == ConnectionStatus.LEVEL_CONNECTING_NO_SERVER_REPLY_YET ||
                    level == ConnectionStatus.LEVEL_CONNECTING_SERVER_REPLIED ||
                    level == ConnectionStatus.LEVEL_WAITING_FOR_USER_INPUT -> ConnectionUi(
                Kind.CONNECTING, R.drawable.ic_stat_vpn_outline, R.color.conn_connecting,
                R.string.state_connecting, R.string.conn_hint_cancel
            )

            level == ConnectionStatus.LEVEL_NOTCONNECTED -> IDLE

            else -> null
        }

        /**
         * Step 1..3 of a connection attempt for the progress text on the connection screen:
         * reaching the server, authenticating, setting up the network.
         */
        @JvmStatic
        fun step(state: String?): Int = when (state) {
            "AUTH", "AUTH_PENDING" -> 2
            "GET_CONFIG", "ASSIGN_IP", "ADD_ROUTES" -> 3
            else -> 1
        }

        private fun failed(@StringRes label: Int, @StringRes hint: Int) = ConnectionUi(
            Kind.FAILED, R.drawable.ic_baseline_close_24, R.color.conn_failed, label, hint
        )
    }
}
