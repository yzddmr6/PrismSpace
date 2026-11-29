package com.yzddmr6.prismspace.prism.compose.vm

import android.content.pm.ApplicationInfo
import java.text.Collator
import java.util.Locale
import com.yzddmr6.prismspace.bridge.SystemAppChoice
import com.yzddmr6.prismspace.bridge.SystemAppOverrideChange
import com.yzddmr6.prismspace.bridge.SystemAppSelectionEntry
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.provisioning.SelectionStatus
import com.yzddmr6.prismspace.provisioning.SystemAppDefaults
import com.yzddmr6.prismspace.provisioning.SystemAppOverride
import com.yzddmr6.prismspace.provisioning.SystemAppTarget

/** A main-space launcher app the user may bring into the dual space by enabling its system package. */
data class SystemAppCandidate(
    val pkg: String,
    val label: String,
    val inDefault: Boolean,
    /** Current profile-side policy target; null = not managed / not reported. */
    val target: SystemAppTarget?,
    /** Current profile-side user override. */
    val override: SystemAppOverride? = null,
)

/** A /data/app OEM preinstall: needs the normal copy + user-confirmed install path. */
data class PreinstalledCandidate(val pkg: String, val label: String)

/** One main-space launcher app as seen by the picker (Android-free input). */
data class MainLauncherApp(
    val pkg: String,
    val label: String,
    val flags: Int,
    val sourceDir: String?,
    val installer: String?,
    val installedInDual: Boolean,
)

/** Output of [commitSelection]: override changes for the profile policy plus preinstalls to stage. */
data class SelectionCommit(val changes: List<SystemAppOverrideChange>, val prepare: List<String>)

/**
 * HyperOS ships OEM apps (gallery, calendar, clock…) as non-system packages directly under
 * /data/app/<Name>/ with no installer, while user installs live in /data/app/~~<rand>/<pkg>-<rand>/
 * (or legacy /data/app/<pkg>-N/). Only the former is "preinstalled" [推测 for other ROMs].
 */
fun isOemDataAppPreinstall(flags: Int, sourceDir: String?, packageName: String, installer: String?): Boolean {
    if (flags and ApplicationInfo.FLAG_SYSTEM != 0) return false
    if (!installer.isNullOrEmpty()) return false
    val path = sourceDir ?: return false
    val parent = path.substringBeforeLast('/', missingDelimiterValue = "")
    if (parent.substringBeforeLast('/', missingDelimiterValue = "") != "/data/app") return false
    val dir = parent.substringAfterLast('/')
    return dir.isNotEmpty() && !dir.startsWith("~~") && !dir.startsWith("$packageName-")
}

/** Splits main-space launcher apps into the two picker groups; critical packages are never offered. */
fun pickerGroups(
    mainApps: List<MainLauncherApp>,
    entries: List<SystemAppSelectionEntry>,
    selfPackage: String,
    locale: Locale = Locale.getDefault(),
): Pair<List<SystemAppCandidate>, List<PreinstalledCandidate>> {
    val byPkg = entries.associateBy { it.pkg }
    val system = ArrayList<SystemAppCandidate>()
    val preinstalled = ArrayList<PreinstalledCandidate>()
    mainApps.filter { it.pkg != selfPackage }.distinctBy { it.pkg }.forEach { app ->
        val entry = byPkg[app.pkg]
        if (entry?.critical == true) return@forEach
        if (app.flags and ApplicationInfo.FLAG_SYSTEM != 0) {
            system += SystemAppCandidate(app.pkg, app.label, entry?.inDefault ?: (app.pkg in SystemAppDefaults.packages),
                entry?.target, entry?.override)
        } else if (!app.installedInDual && isOemDataAppPreinstall(app.flags, app.sourceDir, app.pkg, app.installer)) {
            preinstalled += PreinstalledCandidate(app.pkg, app.label)
        }
    }
    val collator = Collator.getInstance(locale)
    return system.sortedWith { a, b -> collator.compare(a.label, b.label) } to
        preinstalled.sortedWith { a, b -> collator.compare(a.label, b.label) }
}

/** First-run (Pending, or never initialized) proposes the default set; later visits show reality. */
fun preselectedSystemApps(status: SelectionStatus?, candidates: List<SystemAppCandidate>): Set<String> =
    if (status == null || status == SelectionStatus.Pending) candidates.filter { it.inDefault }.mapTo(LinkedHashSet()) { it.pkg }
    else candidates.filter { it.target == SystemAppTarget.Available }.mapTo(LinkedHashSet()) { it.pkg }

/**
 * Overrides only record deviations from the rule result under [statusAfter]: a choice equal to
 * "default set ∧ confirmed" is cleared, anything else is an explicit Enabled/Disabled.
 * Preinstalls are never pre-checked by the caller; every checked one is staged for install.
 *
 * With [preselected], a candidate is only sent when the user toggled it or its stored override must
 * change: every sent package is force-converged, which would otherwise thaw packages the user froze
 * (a frozen camera is still "in the space" and therefore pre-checked).
 */
fun commitSelection(
    statusAfter: SelectionStatus,
    candidates: List<SystemAppCandidate>,
    checked: Set<String>,
    preinstalledChecked: Set<String> = emptySet(),
    preselected: Set<String>? = null,
): SelectionCommit {
    val changes = candidates.mapNotNull { candidate ->
        val desired = candidate.pkg in checked
        val ruleResult = statusAfter == SelectionStatus.Confirmed && candidate.inDefault
        val choice = when {
            desired == ruleResult -> SystemAppChoice.Clear
            desired -> SystemAppChoice.Enabled
            else -> SystemAppChoice.Disabled
        }
        val storedChoice = when (candidate.override) {
            SystemAppOverride.Enabled -> SystemAppChoice.Enabled
            SystemAppOverride.Disabled -> SystemAppChoice.Disabled
            null -> SystemAppChoice.Clear
        }
        val untouched = preselected != null && desired == (candidate.pkg in preselected) && choice == storedChoice
        if (untouched) null else SystemAppOverrideChange(candidate.pkg, choice)
    }
    return SelectionCommit(changes, preinstalledChecked.toList())
}

/** Picker phases. A failed commit returns to [Ready] with an error; the profile status never advances. */
sealed interface SystemAppPickerPhase {
    data object Waiting : SystemAppPickerPhase
    data class NotReady(val reason: String) : SystemAppPickerPhase
    data object Ready : SystemAppPickerPhase
    data object Submitting : SystemAppPickerPhase
    data object Done : SystemAppPickerPhase
}

data class SystemAppPickerUiState(
    val phase: SystemAppPickerPhase = SystemAppPickerPhase.Waiting,
    val status: SelectionStatus? = null,
    val system: List<SystemAppCandidate> = emptyList(),
    val preinstalled: List<PreinstalledCandidate> = emptyList(),
    val checked: Set<String> = emptySet(),
    val preinstalledChecked: Set<String> = emptySet(),
    val error: String? = null,
)

object SystemAppPickerReducer {
    fun loaded(state: SystemAppPickerUiState, status: SelectionStatus?, system: List<SystemAppCandidate>,
               preinstalled: List<PreinstalledCandidate>) = state.copy(
        phase = SystemAppPickerPhase.Ready, status = status, system = system, preinstalled = preinstalled,
        checked = preselectedSystemApps(status, system), preinstalledChecked = emptySet(), error = null,
    )

    fun toggle(state: SystemAppPickerUiState, pkg: String): SystemAppPickerUiState = when {
        state.phase != SystemAppPickerPhase.Ready -> state
        state.system.any { it.pkg == pkg } -> state.copy(checked = state.checked.toggled(pkg))
        state.preinstalled.any { it.pkg == pkg } -> state.copy(preinstalledChecked = state.preinstalledChecked.toggled(pkg))
        else -> state
    }

    fun submitting(state: SystemAppPickerUiState) =
        if (state.phase == SystemAppPickerPhase.Ready) state.copy(phase = SystemAppPickerPhase.Submitting, error = null) else state

    /** @param confirmedStatus the profile status reported after a successful commit; ignored on failure. */
    fun committed(state: SystemAppPickerUiState, success: Boolean, error: String?, confirmedStatus: SelectionStatus?) =
        if (success) state.copy(phase = SystemAppPickerPhase.Done, status = confirmedStatus, error = null)
        else state.copy(phase = SystemAppPickerPhase.Ready, error = error)

    /**
     * 稍后 always leaves the page: it changes no system app (spec 「稍后再改」), so an unreachable space
     * cannot hold the user here. [recorded] is whether the profile-side deferral was stored.
     */
    fun left(state: SystemAppPickerUiState, recorded: Boolean) =
        state.copy(phase = SystemAppPickerPhase.Done, status = if (recorded) SelectionStatus.Deferred else state.status, error = null)

    /** What the page does when the space's usability changes while it is open. */
    fun onSpaceUsability(state: SystemAppPickerUiState, usability: SpaceUsability): SpaceChangeReaction = when {
        state.phase is SystemAppPickerPhase.NotReady && usability == SpaceUsability.Usable -> SpaceChangeReaction.Reload
        state.phase == SystemAppPickerPhase.Ready && usability != SpaceUsability.Usable && usability != SpaceUsability.Unknown ->
            SpaceChangeReaction.NotReady(usability.name)
        else -> SpaceChangeReaction.None
    }

    private fun Set<String>.toggled(pkg: String) = if (pkg in this) this - pkg else this + pkg
}

sealed interface SpaceChangeReaction {
    data object None : SpaceChangeReaction
    /** The space became usable while the page could not read it: read it now. */
    data object Reload : SpaceChangeReaction
    /** The space stopped being usable under a loaded page: say so instead of failing on confirm. */
    data class NotReady(val reason: String) : SpaceChangeReaction
}
