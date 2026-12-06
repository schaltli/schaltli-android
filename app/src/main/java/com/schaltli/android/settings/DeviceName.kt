package com.schaltli.android.settings

/**
 * The device's own name and the commands addressed to it (the designer's
 * docs/2026-12-02-device-name-and-commands.md, #87 and #88), the parts with
 * no Android in them.
 *
 * The rules are the boards' src/settings/DeviceName.h and the designer's
 * lib/device-name.ts word for word, each tested against the same table of
 * cases: 1 to 31 characters of a-z, 0-9 and '-', no '-' at either end, not
 * "all" (reserved for schaltli/cmnd/device/all). A name that breaks them is
 * refused with its reason, never rewritten.
 *
 * On a phone the name labels it and addresses its commands; its hostname is
 * Android's.
 */
object DeviceName {
    // 31: a board's DHCP hostname can be no longer (ESP-IDF), and the name is
    // the hostname and the address at once (the user, 2026-12-02).
    const val MAX_LENGTH = 31

    enum class Problem(val reason: String) {
        None(""),
        TooLong("At most 31 characters"),
        BadCharacter("Only a-z, 0-9 and -"),
        Hyphen("Not at the start or end: -"),
        Reserved("\"all\" is reserved"),
        Taken("Another device is named the same"),
    }

    private fun allowed(c: Char) = c in 'a'..'z' || c in '0'..'9' || c == '-'

    /** What is wrong with [name], or None. Empty is None: the default. */
    fun check(name: String): Problem {
        if (name.isEmpty()) return Problem.None
        if (!name.all(::allowed)) return Problem.BadCharacter
        if (name.length > MAX_LENGTH) return Problem.TooLong
        if (name.first() == '-' || name.last() == '-') return Problem.Hyphen
        if (name == "all") return Problem.Reserved
        return Problem.None
    }

    /**
     * The name of a device given none: the app's own client id
     * ("android-1a2b3c4d"), short already; a board's is "schaltli-" and what
     * follows the last '-' of its client id, the MAC in hex.
     */
    fun defaultFor(clientId: String): String {
        val lower = clientId.lowercase()
        if (lower.startsWith("android-") && check(lower) == Problem.None) return lower
        val tail = lower.substringAfterLast('-')
        val usable = tail.filter { allowed(it) && it != '-' }.takeLast(12)
        return if (usable.isEmpty()) "schaltli" else "schaltli-$usable"
    }

    fun effective(stored: String, clientId: String): String = stored.ifEmpty { defaultFor(clientId) }

    // --- The commands (schaltli/cmnd/device/<name> and .../all)

    sealed class Command {
        object Empty : Command()
        object Unknown : Command()
        object Restart : Command()
        object DisplayOn : Command()
        object DisplayOff : Command()
        data class Dim(val level: Int) : Command()
        /** «Then» at once: the night screen, or dark (designer docs/2026-12-06-night-screen.md). */
        object Idle : Command()
    }

    /** Plain text, lower case, surrounding whitespace trimmed, as the boards read it. */
    fun parse(payload: String): Command {
        val p = payload.trim()
        return when {
            p.isEmpty() -> Command.Empty
            p == "restart" -> Command.Restart
            p == "display-on" -> Command.DisplayOn
            p == "display-off" -> Command.DisplayOff
            p == "idle" -> Command.Idle
            p.startsWith("dim ") -> {
                val n = p.substring(4).trim()
                if (n.isEmpty() || n.length > 3 || !n.all { it in '0'..'9' }) return Command.Unknown
                val level = n.toInt()
                if (level > 100) Command.Unknown else Command.Dim(level)
            }
            else -> Command.Unknown
        }
    }

    /** What schaltli/state/device/<name>/display says. */
    fun displayState(lit: Boolean, level: Int, canDim: Boolean, idle: Boolean = false): String = when {
        !lit -> "off"
        idle -> "idle"  // the night screen, whatever its brightness
        !canDim || level >= 100 -> "on"
        else -> "dim $level"
    }

    /**
     * The other devices on the broker: per client id the name its hello gave
     * (the default when it gave none, or an older app's model) and whether its
     * status says online. This phone's own id is never kept.
     */
    class PeerNames(private val ownClientId: String) {
        private data class Peer(var name: String = "", var named: Boolean = false, var online: Boolean = false)

        private val peers = HashMap<String, Peer>()

        @Synchronized
        fun hello(clientId: String, name: String?, cleared: Boolean = false) {
            if (clientId == ownClientId) return
            if (cleared) {
                peers.remove(clientId)
                return
            }
            val peer = peers.getOrPut(clientId) { Peer() }
            peer.name = if (name.isNullOrEmpty() || check(name) != Problem.None) defaultFor(clientId) else name
            peer.named = true
        }

        @Synchronized
        fun status(clientId: String, online: Boolean) {
            if (clientId == ownClientId) return
            val peer = peers.getOrPut(clientId) { Peer() }
            peer.online = online
            if (!peer.named) peer.name = defaultFor(clientId)
        }

        @Synchronized
        fun taken(name: String): Boolean =
            name.isNotEmpty() && peers.values.any { it.online && it.named && it.name == name }

        @Synchronized
        fun size(): Int = peers.size
    }
}
