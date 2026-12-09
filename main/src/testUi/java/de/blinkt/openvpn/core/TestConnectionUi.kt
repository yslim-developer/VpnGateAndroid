/*
 * Copyright (c) 2012-2026 Arne Schwabe
 * Distributed under the GNU GPL v2 with additional terms. For full terms see the file doc/LICENSE.txt
 */
package de.blinkt.openvpn.core

import de.blinkt.openvpn.R
import de.blinkt.openvpn.fragments.ConnectionUi
import de.blinkt.openvpn.fragments.ConnectionUi.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TestConnectionUi {
    private fun kind(state: String, level: ConnectionStatus) = ConnectionUi.from(state, level)?.kind

    @Test
    fun mapsEachStateToKind() {
        assertEquals(Kind.CONNECTING, kind("CONNECTING", ConnectionStatus.LEVEL_CONNECTING_NO_SERVER_REPLY_YET))
        assertEquals(Kind.CONNECTING, kind("AUTH", ConnectionStatus.LEVEL_CONNECTING_SERVER_REPLIED))
        assertEquals(Kind.CONNECTED, kind("CONNECTED", ConnectionStatus.LEVEL_CONNECTED))
        assertEquals(Kind.IDLE, kind("NOPROCESS", ConnectionStatus.LEVEL_NOTCONNECTED))
        assertEquals(Kind.PAUSED, kind("USERPAUSE", ConnectionStatus.LEVEL_VPNPAUSED))
        assertEquals(Kind.WARNING, kind("NONETWORK", ConnectionStatus.LEVEL_NONETWORK))
        assertNull(ConnectionUi.from("COMPRESSION_ENABLED", ConnectionStatus.UNKNOWN_LEVEL))
    }

    @Test
    fun distinguishesFailureCauses() {
        assertEquals(R.string.conn_failed_auth,
            ConnectionUi.from("AUTH_FAILED", ConnectionStatus.LEVEL_AUTH_FAILED)!!.label)
        // OpenVPN 3 event
        assertEquals(R.string.conn_failed_auth,
            ConnectionUi.from("AUTH_FAILED", ConnectionStatus.UNKNOWN_LEVEL)!!.label)
        assertEquals(R.string.conn_failed_timeout,
            ConnectionUi.from("CONNECTION_TIMEOUT", ConnectionStatus.UNKNOWN_LEVEL)!!.label)
        assertEquals(R.string.conn_failed_permission,
            ConnectionUi.from("USER_VPN_PERMISSION_CANCELLED", ConnectionStatus.LEVEL_NOTCONNECTED)!!.label)
        val noReply = ConnectionUi.from("CONNECTRETRY", ConnectionStatus.LEVEL_CONNECTING_NO_SERVER_REPLY_YET)!!
        assertEquals(R.string.conn_no_reply, noReply.label)
        assertTrue(noReply.showProgress)
    }

    @Test
    fun failureSurvivesProcessExitUntilNextAttempt() {
        var ui = ConnectionUi.next(null, "AUTH_FAILED", ConnectionStatus.LEVEL_AUTH_FAILED)
        ui = ConnectionUi.next(ui, "EXITING", ConnectionStatus.LEVEL_NOTCONNECTED)
        ui = ConnectionUi.next(ui, "NOPROCESS", ConnectionStatus.LEVEL_NOTCONNECTED)
        assertEquals(R.string.conn_failed_auth, ui.label)

        ui = ConnectionUi.next(ui, "VPN_GENERATE_CONFIG", ConnectionStatus.LEVEL_START)
        assertEquals(Kind.CONNECTING, ui.kind)
    }

    @Test
    fun unknownStateKeepsPreviousUi() {
        val connected = ConnectionUi.next(null, "CONNECTED", ConnectionStatus.LEVEL_CONNECTED)
        assertEquals(connected, ConnectionUi.next(connected, "WARN", ConnectionStatus.UNKNOWN_LEVEL))
        assertEquals(Kind.IDLE, ConnectionUi.next(null, "FOO", ConnectionStatus.UNKNOWN_LEVEL).kind)
    }

    @Test
    fun userDisconnectShowsIdle() {
        val connected = ConnectionUi.next(null, "CONNECTED", ConnectionStatus.LEVEL_CONNECTED)
        assertEquals(Kind.IDLE, ConnectionUi.next(connected, "NOPROCESS", ConnectionStatus.LEVEL_NOTCONNECTED).kind)
    }

    @Test
    fun connectingSteps() {
        assertEquals(1, ConnectionUi.step("TCP_CONNECT"))
        assertEquals(2, ConnectionUi.step("AUTH"))
        assertEquals(3, ConnectionUi.step("ASSIGN_IP"))
        assertEquals(1, ConnectionUi.step(null))
    }
}
