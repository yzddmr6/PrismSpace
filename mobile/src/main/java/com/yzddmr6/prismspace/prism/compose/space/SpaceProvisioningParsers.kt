package com.yzddmr6.prismspace.prism.compose.space

sealed class PmCreateOutcome {
    data class Created(val userId: Int) : PmCreateOutcome()
    object LimitReached : PmCreateOutcome()
    /** OS per-user managed-profile cap exceeded (standard Android allows 1). */
    object ManagedProfileLimit : PmCreateOutcome()
    data class Failed(val reason: String?) : PmCreateOutcome()
}
sealed class PmRemoveOutcome {
    object Removed : PmRemoveOutcome()
    data class Failed(val reason: String?) : PmRemoveOutcome()
}

private val CREATE_ID = Regex("""created user id (\d+)""", RegexOption.IGNORE_CASE)

fun parsePmCreateOutput(lines: List<String>?): PmCreateOutcome {
    if (lines.isNullOrEmpty()) return PmCreateOutcome.Failed(null)
    val joined = lines.joinToString("\n")
    CREATE_ID.find(joined)?.let { return PmCreateOutcome.Created(it.groupValues[1].toInt()) }
    val low = joined.lowercase()
    if (low.contains("cannot add more profiles")) return PmCreateOutcome.ManagedProfileLimit
    if (low.contains("maximum number of users") || low.contains("limit reached"))
        return PmCreateOutcome.LimitReached
    return PmCreateOutcome.Failed(lines.firstOrNull {
        val line = it.trim()
        line.isNotEmpty() && line != "END" && !line.startsWith("PRISM_SIDE_EFFECT_") &&
            !line.startsWith("PRISM_PROVISION_")
    })
}

fun parsePmRemoveOutput(lines: List<String>?): PmRemoveOutcome {
    if (lines.isNullOrEmpty()) return PmRemoveOutcome.Failed(null)
    val joined = lines.joinToString("\n")
    if (joined.contains("Success:", ignoreCase = true)) return PmRemoveOutcome.Removed
    return PmRemoveOutcome.Failed(lines.firstOrNull { it.isNotBlank() } ?: joined)
}

/** current = 1 (main) + currentManaged; Unknown when maxUsers null. */
fun computeCap(maxUsers: Int?, currentManaged: Int): SpaceCapProbe =
    if (maxUsers == null) SpaceCapProbe.Unknown
    else SpaceCapProbe.Known(max = maxUsers, current = 1 + currentManaged)

/** A low vendor property is precisely what the root flow temporarily raises. */
internal fun effectiveMaxUsers(property: Int?, resource: Int?): Int? =
    listOfNotNull(property?.takeIf { it > 0 }, resource?.takeIf { it > 0 }).maxOrNull()

internal const val ROOT_DELETE_REFUSED = "PRISM_DELETE_REFUSED"

/**
 * The privileged removal, verified in the same shell immediately before `pm remove-user` (the
 * deletable scope of the space-lifecycle spec). It removes [userId] only when all of these hold:
 * - its `dumpsys user` block says `Type: android.os.usertype.profile.MANAGED`;
 * - its UserInfo line carries `parentId=<parentUserId>` after the closing brace (the user name sits
 *   inside the braces and can never satisfy this);
 * - the owners list is readable (`N owner(s):` or `no owners`) and complete (exactly N admin lines,
 *   none for `no owners`), and either a ProfileOwner line names
 *   [ownerPackage] for [userId], or [userId] has no owner line at all and [ownerPackage] is installed
 *   there (exact `package:` line).
 * Any other case prints `PRISM_DELETE_REFUSED <reason> user=<id>` and exits 42 without removing.
 */
internal fun buildVerifiedRootRemovalCommand(userId: Int, parentUserId: Int, ownerPackage: String): String {
    require(userId >= 0) { "Invalid user id $userId" }
    require(parentUserId >= 0) { "Invalid parent user id $parentUserId" }
    require(userId != parentUserId) { "Refusing to remove the calling user $userId" }
    val pkg = ownerPackage.replace(".", "\\.")
    fun refuse(reason: String) = "{ echo ${shellQuote("$ROOT_DELETE_REFUSED $reason user=$userId")}; exit 42; }"
    fun lines(variable: String) = "printf '%s\\n' \"\$$variable\""
    val header = "^[[:space:]]*UserInfo\\{$userId:"
    val managed = "^[[:space:]]*Type:[[:space:]]*android\\.os\\.usertype\\.profile\\.MANAGED[[:space:]]*$"
    val child = "$header.*\\}[^}]*[[:space:]]parentId=$parentUserId([[:space:]]|$)"
    val ownersRead = "^[[:space:]]*([0-9]+[[:space:]]+owners?:|no owners)[[:space:]]*$"
    val anyOwner = "^[[:space:]]*User[[:space:]]+$userId:[[:space:]]*admin="
    val ownersCount = "s/^[[:space:]]*([0-9]+)[[:space:]]+owners?:[[:space:]]*$/\\1/p"
    val anyAdmin = "^[[:space:]]*User[[:space:]]+[0-9]+:[[:space:]]*admin=[A-Za-z0-9_.]+/[^,[:space:]]+,"
    val ownOwner = "^[[:space:]]*User[[:space:]]+$userId:[[:space:]]*admin=$pkg/[^,]+,.*ProfileOwner"
    return listOf(
        "D=\"\$(dumpsys user 2>/dev/null)\"",
        "${lines("D")} | grep -A2 -E ${shellQuote(header)} | grep -Eq ${shellQuote(managed)} || ${refuse("type")}",
        "${lines("D")} | grep -Eq ${shellQuote(child)} || ${refuse("parent")}",
        "O=\"\$(dpm list-owners 2>/dev/null)\"",
        "${lines("O")} | grep -Eiq ${shellQuote(ownersRead)} || ${refuse("owners_unreadable")}",
        // An admin line this check cannot read would make its user look ownerless: the count must match.
        "OD=\"\$(${lines("O")} | sed -nE ${shellQuote(ownersCount)} | head -n 1)\"",
        "OL=\"\$(${lines("O")} | grep -Ec ${shellQuote(anyAdmin)})\"",
        "[ \"\${OD:-0}\" = \"\${OL:-0}\" ] || ${refuse("owners_unreadable")}",
        "if ${lines("O")} | grep -Eq ${shellQuote(anyOwner)}; then " +
            "${lines("O")} | grep -Eq ${shellQuote(ownOwner)} || ${refuse("owner_mismatch")}; " +
            "else pm list packages --user $userId ${shellQuote(ownerPackage)} 2>/dev/null | " +
            "grep -Fxq ${shellQuote("package:$ownerPackage")} || ${refuse("not_installed")}; fi",
        "pm remove-user $userId",
    ).joinToString("\n")
}

/** The verification's refusal reason (`type`, `parent`, `owners_unreadable`, `owner_mismatch`,
 *  `not_installed`); null when the shell did not refuse. */
internal fun rootRemovalRefusal(lines: List<String>?): String? =
    lines.orEmpty().firstOrNull { it.startsWith("$ROOT_DELETE_REFUSED ") }
        ?.removePrefix("$ROOT_DELETE_REFUSED ")?.substringBefore(' ')
