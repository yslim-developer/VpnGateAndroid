package de.blinkt.openvpn.vpngate

import de.blinkt.openvpn.VpnProfile
import de.blinkt.openvpn.core.ConfigParser
import java.io.StringReader
import java.util.Locale

object VpnGateProfileConnector {
    private const val PREFIX = "VPN Gate "

    fun toProfile(server: VpnGateServer): VpnProfile {
        require(server.openVpnConfig.lineSequence().any { it.trimStart().startsWith("remote ") }) {
            "VPN Gate profile has no remote server"
        }
        val parser = ConfigParser()
        parser.parseConfig(StringReader(server.openVpnConfig))
        return parser.convertProfile().apply {
            mName = profileName(server)
            mProfileCreator = "VPN Gate"
        }
    }

    /** The profile name identifies the server: "VPN Gate <country code> <host name>". */
    fun profileName(server: VpnGateServer) = "$PREFIX${server.countryCode} ${server.hostName}"

    /** Country code and host name of a profile made by [toProfile], or null for other profiles. */
    fun parseProfileName(name: String?): Pair<String, String>? {
        if (name == null || !name.startsWith(PREFIX)) return null
        val parts = name.removePrefix(PREFIX).split(' ', limit = 2)
        return if (parts.size == 2 && parts.all { it.isNotBlank() }) parts[0] to parts[1] else null
    }

    /** Flag emoji for a two-letter country code, empty if the code is not one. */
    fun flag(countryCode: String): String {
        val code = countryCode.uppercase(Locale.ROOT)
        if (code.length != 2 || !code.all { it in 'A'..'Z' }) return ""
        return code.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("")
    }

    /** "🇯🇵 Japan · host": country in the user's language, falling back to the feed's name. */
    fun serverLabel(countryCode: String, feedCountryName: String?, hostName: String): String {
        val localized = Locale("", countryCode).displayCountry
        val country = localized.takeIf { it.isNotBlank() && !it.equals(countryCode, true) }
            ?: feedCountryName?.takeIf { it.isNotBlank() } ?: countryCode
        return "${flag(countryCode)} $country · $hostName".trim()
    }
}
