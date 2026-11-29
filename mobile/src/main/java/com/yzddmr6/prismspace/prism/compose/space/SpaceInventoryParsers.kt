package com.yzddmr6.prismspace.prism.compose.space

/**
 * Pure parsers for the user-triggered privileged space inventory (design D4). Each reads one shell
 * output as captured on a device; whatever a parser cannot read stays null / [OwnersFact.Unknown],
 * and an unknown fact never makes a space deletable.
 */

/** One user block of `dumpsys user`. Facts that were not printed stay null. */
data class InventoryUser(
    val userId: Int,
    /** Platform user type, e.g. `android.os.usertype.profile.MANAGED`. */
    val type: String?,
    /** Flag names inside `Flags: N (A|B|C)`, unknown tokens kept as printed; null when no Flags line. */
    val flags: Set<String>?,
    /** `parentId=N` on the UserInfo line; absent for a user that is nobody's child. */
    val parentId: Int?,
    /** `<partial>` on the UserInfo line or a PARTIAL flag: a half-created user. */
    val partial: Boolean,
    val state: String?,
    /** `<removing>` on the UserInfo line: the system is removing this user (it is also marked partial and
     *  disabled meanwhile). Not a leftover: it disappears by itself. */
    val removing: Boolean = false,
) {
    /** A DISABLED flag: e.g. a profile left behind by an interrupted creation, invisible to the public profile list. */
    val disabled: Boolean? get() = flags?.contains("DISABLED")
}

private val USER_INFO = Regex("""^(\s*)UserInfo\{(\d+):.*\}([^}]*)$""")
private val TYPE_LINE = Regex("""^\s*Type:\s*(\S+)\s*$""")
private val FLAGS_LINE = Regex("""^\s*Flags:\s*\d+\s*\(([^)]*)\)\s*$""")
private val STATE_LINE = Regex("""^\s*State:\s*(\S+)\s*$""")
private val PARENT_ID = Regex("""(?:^|\s)parentId=(\d+)(?:\s|$)""")

/**
 * `dumpsys user` → its user blocks. A block is the UserInfo line plus the following lines indented
 * deeper than it; anything else in the dump (restrictions, user types) is never read as a user fact.
 * The user name sits between the first `:` and the last `}` and is never parsed or trusted.
 */
fun parseDumpsysUsers(lines: List<String>?): List<InventoryUser> {
    if (lines.isNullOrEmpty()) return emptyList()
    val users = ArrayList<InventoryUser>()
    var i = 0
    while (i < lines.size) {
        val head = USER_INFO.find(lines[i])
        if (head == null) { i++; continue }
        val indent = head.groupValues[1].length
        val attributes = head.groupValues[3]
        var type: String? = null
        var flags: Set<String>? = null
        var state: String? = null
        var j = i + 1
        while (j < lines.size) {
            val line = lines[j]
            if (line.isNotBlank() && line.length - line.trimStart().length <= indent) break
            TYPE_LINE.find(line)?.let { type = it.groupValues[1] }
            FLAGS_LINE.find(line)?.let { m -> flags = m.groupValues[1].split('|').map(String::trim).filter(String::isNotEmpty).toSet() }
            STATE_LINE.find(line)?.let { state = it.groupValues[1] }
            j++
        }
        users += InventoryUser(
            userId = head.groupValues[2].toInt(),
            type = type,
            flags = flags,
            parentId = PARENT_ID.find(attributes)?.groupValues?.get(1)?.toInt(),
            partial = "<partial>" in attributes || flags?.contains("PARTIAL") == true,
            state = state,
            removing = "<removing>" in attributes,
        )
        i = j
    }
    return users
}

/** One `dpm list-owners` admin line. */
data class OwnerEntry(val packageName: String, val profileOwner: Boolean)

/** What `dpm list-owners` says. [Unknown]: no output or a format this parser does not know. */
sealed interface OwnersFact {
    data object Unknown : OwnersFact
    /** The owners list was read; a user absent from [owners] has no owner. */
    data class Known(val owners: Map<Int, List<OwnerEntry>>) : OwnersFact
}

private val OWNERS_HEADER = Regex("""^\s*(\d+)\s+owners?:\s*$""")
private val NO_OWNERS = Regex("""^\s*no owners\s*$""", RegexOption.IGNORE_CASE)
private val OWNER_LINE = Regex("""^\s*User\s+(\d+):\s*admin=([A-Za-z0-9_.]+)/[^,\s]+,(.*)$""")

/**
 * Known only when the list is complete: `no owners`, or an `N owner(s):` header followed by exactly N
 * admin lines this parser can read. A header whose count the parsed lines do not match (an admin line
 * in a format not known here) is [OwnersFact.Unknown]: a user whose owner line was not understood
 * would otherwise read as "no owner" and could enter the deletable scope.
 */
fun parseDpmOwners(lines: List<String>?): OwnersFact {
    val text = lines.orEmpty().filter(String::isNotBlank)
    if (text.isEmpty()) return OwnersFact.Unknown
    val entries = text.mapNotNull { OWNER_LINE.find(it) }.map { m ->
        m.groupValues[1].toInt() to OwnerEntry(m.groupValues[2], profileOwner = "ProfileOwner" in m.groupValues[3])
    }
    val declared = when {
        text.any { NO_OWNERS.matches(it) } -> 0
        else -> text.firstNotNullOfOrNull { OWNERS_HEADER.find(it)?.groupValues?.get(1)?.toIntOrNull() }
            ?: return OwnersFact.Unknown
    }
    if (entries.size != declared) return OwnersFact.Unknown
    return OwnersFact.Known(entries.groupBy({ it.first }, { it.second }))
}

/** Owner of one user as far as the facts go: never guessed. */
sealed interface OwnerFact {
    data object Unknown : OwnerFact
    data object None : OwnerFact
    data class Package(val packageName: String) : OwnerFact
}

fun OwnersFact.ownerOf(userId: Int): OwnerFact = when (this) {
    OwnersFact.Unknown -> OwnerFact.Unknown
    is OwnersFact.Known -> {
        val packages = owners[userId].orEmpty().map { it.packageName }.distinct()
        when (packages.size) {
            0 -> OwnerFact.None
            1 -> OwnerFact.Package(packages.single())
            else -> OwnerFact.Unknown
        }
    }
}

internal const val INVENTORY_PACKAGE_MARKER = "PRISM_PKG_USER"

/** One privileged command answering "is [packageName] installed in each of [userIds]". */
internal fun buildPackagePresenceCommand(userIds: List<Int>, packageName: String): String =
    userIds.joinToString("; ") { id ->
        require(id >= 0) { "Invalid user id $id" }
        "echo '$INVENTORY_PACKAGE_MARKER $id'; pm list packages --user $id ${shellQuote(packageName)} 2>&1"
    }

/**
 * Output of [buildPackagePresenceCommand] → installed per user. `pm list packages` filters by
 * substring, so only an exact `package:<name>` line counts; an error line or a missing section is
 * unknown (absent from the map), never "not installed".
 */
fun parsePackagePresence(lines: List<String>?, packageName: String): Map<Int, Boolean> {
    val result = LinkedHashMap<Int, Boolean>()
    var current: Int? = null
    var found = false
    var error = false
    fun close() {
        current?.let { if (!error) result[it] = found }
    }
    lines.orEmpty().forEach { raw ->
        val line = raw.trim()
        if (line.startsWith("$INVENTORY_PACKAGE_MARKER ")) {
            close()
            current = line.removePrefix("$INVENTORY_PACKAGE_MARKER ").trim().toIntOrNull()
            found = false
            error = false
        } else if (current != null) {
            when {
                line == "package:$packageName" -> found = true
                line.startsWith("Error", ignoreCase = true) || line.startsWith("Failure", ignoreCase = true) ||
                    "Exception" in line -> error = true
            }
        }
    }
    close()
    return result
}

private val LISTED_USER = Regex("""UserInfo\{(\d+):""")

/** `pm list users` → the listed user ids; null when there was no output to read. */
fun parseListedUserIds(lines: List<String>?): Set<Int>? {
    if (lines.isNullOrEmpty()) return null
    val ids = lines.flatMap { line -> LISTED_USER.findAll(line).map { it.groupValues[1].toInt() }.toList() }.toSet()
    return ids.takeIf { it.isNotEmpty() || lines.any { it.contains("Users:") } }
}
