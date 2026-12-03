package com.tracerplay.bike

/** One way of asking Android for the bike's network. A null [ssid] means "any name starting LB#". */
data class JoinWay(val ssid: String?, val wpa3: Boolean, val bssid: String? = null) {
    fun key() = "${ssid ?: ""}|$wpa3"
    override fun toString() = (ssid?.let { "\"$it\"" } ?: "name ${JoinPolicy.LINKBOX_PREFIX}...") +
        (bssid?.let { " at $it" } ?: "") + if (wpa3) ", WPA3" else ", WPA2"
}

/** What the latest Wi-Fi scan says about the bike. */
sealed interface Scan {
    /** The scan saw other networks but not the bike's: the bike is off or away. */
    data object NotInRange : Scan
    /** No results or no permission: it cannot tell. */
    data object Unknown : Scan
    data class Seen(val ssid: String, val bssid: String?) : Scan
}

/**
 * The decisions of getting onto the bike's Wi-Fi, pure so they are tested: what to do next, which
 * ways to ask Android and in what order, how long to wait after a failed round, and which addresses
 * to try for the dash. The adapter ([BikeWifi]) only does what these say.
 */
object JoinPolicy {
    /** The Yamaha LinkBox's Wi-Fi names start with this. */
    const val LINKBOX_PREFIX = "LB#"
    const val FIXED_HOST = "192.168.0.1"
    const val RETRY_JOIN_MILLIS = 15_000L
    const val MAX_RETRY_JOIN_MILLIS = 120_000L

    sealed interface Move {
        /**
         * Screen off and nothing to ask without Android's dialog (no remembered access point, or no
         * external power): wait for the bike's power or for Android to join by itself. Android
         * blocklists the bike Wi-Fi suggestion (no internet), so it may never.
         */
        data object WaitScreenOff : Move
        /** No password saved, or Android older than Q: the rider joins the bike's Wi-Fi in Android settings. */
        data class WaitForManualJoin(val needsPassword: Boolean) : Move
        /** Screen off on external power: ask for the exact access point approved before (no dialog). */
        data class AskRemembered(val way: JoinWay) : Move
        /** The bike's network is not in range: wait without asking (each request drops other Wi-Fi ~30 s). */
        data object WaitOutOfRange : Move
        data class Ask(val ways: List<JoinWay>) : Move
    }

    class Inputs(
        val screenOff: Boolean,
        val externalPower: Boolean,
        val password: String,
        val sdkSupportsSpecifier: Boolean,
        val remembered: JoinWay?,
        /** Only read when a scan is needed (it is not free). */
        val scan: () -> Scan,
        val configuredSsid: String?,
        /** The way that worked last time, "ssid|wpa3". */
        val savedMethod: String,
    )

    fun decide(i: Inputs): Move {
        // Screen off: Android's network dialog cannot be answered, but the access point the rider
        // approved before needs none. The scan cache is stale with the screen off (421 s measured).
        // Ask only on external power (the bike powers the phone): each request drops any other
        // Wi-Fi for ~30 s on the single-radio 7T.
        val screenOff = i.screenOff && i.password.isNotBlank()
        if (screenOff && (i.remembered == null || !i.externalPower)) return Move.WaitScreenOff
        if (i.password.isBlank() || !i.sdkSupportsSpecifier) return Move.WaitForManualJoin(needsPassword = i.password.isBlank())
        if (screenOff && i.remembered != null) return Move.AskRemembered(i.remembered)
        val seen = i.scan()
        if (seen == Scan.NotInRange) return Move.WaitOutOfRange
        return Move.Ask(ways(i.remembered, seen as? Scan.Seen, i.configuredSsid, i.savedMethod))
    }

    /**
     * Exact access points first (a rider-approved one joins without Android's dialog), then the rest
     * with the way that worked last time first: configured name and the `LB#` prefix, WPA2 then WPA3
     * (these show Android's one-tap dialog).
     */
    fun ways(remembered: JoinWay?, seen: Scan.Seen?, name: String?, savedMethod: String): List<JoinWay> {
        val all = mutableListOf<JoinWay>()
        val wpa3 = remembered?.wpa3 ?: (savedMethod.substringAfter('|', "false") == "true")
        remembered?.let { all += it }
        if (seen?.bssid != null && seen.bssid != remembered?.bssid) all += JoinWay(seen.ssid, wpa3, seen.bssid)
        if (name != null) all += JoinWay(name, false)
        all += JoinWay(null, false)
        if (name != null) all += JoinWay(name, true)
        all += JoinWay(null, true)
        val (exact, others) = all.partition { it.bssid != null }
        return exact + others.sortedByDescending { it.key() == savedMethod }
    }

    /** The remembered access point ("ssid|bssid") as a way, if both halves are known. */
    fun remembered(accessPoint: String, wpa3: Boolean): JoinWay? {
        val ssid = accessPoint.substringBefore('|', "")
        val bssid = accessPoint.substringAfter('|', "")
        if (ssid.isBlank() || bssid.isBlank()) return null
        return JoinWay(ssid, wpa3, bssid)
    }

    fun isBikeSsid(ssid: String?, configured: String?): Boolean =
        ssid != null && (ssid.startsWith(LINKBOX_PREFIX) || (!configured.isNullOrBlank() && ssid == configured))

    /** Wait before the next round after [failedRounds] failures in a row: 15 s, 30 s, 60 s, then 120 s, so Android's dialog does not keep coming back. */
    fun retryDelayMillis(failedRounds: Int): Long =
        (RETRY_JOIN_MILLIS shl (failedRounds - 1).coerceIn(0, 3)).coerceAtMost(MAX_RETRY_JOIN_MILLIS)

    /** Wait before checking again for a non-asking [move]. */
    fun waitMillis(move: Move, hurrying: Boolean, externalPower: Boolean): Long = when (move) {
        Move.WaitScreenOff -> when {
            !externalPower -> 60_000L
            hurrying -> 3_000L
            else -> 30_000L
        }
        is Move.WaitForManualJoin -> if (hurrying) 5_000L else 30_000L
        Move.WaitOutOfRange -> if (hurrying) 3_000L else 30_000L
        is Move.Ask, is Move.AskRemembered -> 0L
    }

    /**
     * Where the dash may be, in the order to try: the address set by hand, the one that worked last
     * time, the network's gateway, its DHCP server, then the Yamaha's fixed 192.168.0.1.
     */
    fun dashCandidates(configured: String, lastWorked: String, gateway: String?, dhcpServer: String?): List<Pair<String, String>> {
        val list = mutableListOf<Pair<String, String>>()
        configured.takeIf { it.isNotBlank() }?.let { list += it to "the address set by hand" }
        lastWorked.takeIf { it.isNotBlank() }?.let { list += it to "the address that worked last time" }
        gateway?.let { list += it to "the gateway of the bike's network" }
        dhcpServer?.let { list += it to "the bike network's DHCP server" }
        list += FIXED_HOST to "the Yamaha dash's fixed address"
        return list.distinctBy { it.first }.filterNot { it.first.startsWith("127.") }
    }
}

/** The failed-rounds counter: reset when the network is joined, when power comes on, and when the bike is out of range. */
class JoinBackoff {
    var failedRounds = 0
        private set

    /** One more failed round; the wait before the next. */
    fun failed(): Long { failedRounds++; return JoinPolicy.retryDelayMillis(failedRounds) }

    fun reset() { failedRounds = 0 }
}
