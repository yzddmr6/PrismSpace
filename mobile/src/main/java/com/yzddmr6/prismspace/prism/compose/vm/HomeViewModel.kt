package com.yzddmr6.prismspace.prism.compose.vm

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.prism.failure.FailureCenter
import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yzddmr6.prismspace.prism.compose.space.isCountedClone
import com.yzddmr6.prismspace.analytics.CrashMarker
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.controller.ClonePreparationStore
import com.yzddmr6.prismspace.prism.compose.component.PrismLevel
import com.yzddmr6.prismspace.prism.compose.space.SpaceRepository
import com.yzddmr6.prismspace.prism.compose.space.SpaceRepositoryProvider
import com.yzddmr6.prismspace.prism.compose.space.SpaceSnapshot
import com.yzddmr6.prismspace.prism.compose.space.SpaceStateRepository
import com.yzddmr6.prismspace.prism.compose.space.KnownSpace
import com.yzddmr6.prismspace.prism.compose.space.SpaceAction
import com.yzddmr6.prismspace.prism.compose.space.SpaceCategory
import com.yzddmr6.prismspace.prism.compose.space.currentSpaceCatalog
import com.yzddmr6.prismspace.prism.compose.space.SpaceActionRunner
import com.yzddmr6.prismspace.prism.compose.space.SpacePresentation
import com.yzddmr6.prismspace.prism.compose.space.SpacePresentationKind
import com.yzddmr6.prismspace.prism.compose.space.presentSpace
import com.yzddmr6.prismspace.prism.compose.space.primaryAction
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.transfer.TransferLedger
import com.yzddmr6.prismspace.prism.transfer.transferRowModel
import com.yzddmr6.prismspace.util.Apps
import com.yzddmr6.prismspace.util.PrismLocale
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.Users.Companion.toId
import com.yzddmr6.prismspace.space.SpaceState
import com.yzddmr6.prismspace.util.UserHandles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.yzddmr6.prismspace.prism.failure.FailureRetry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
/** The 双开状态 row label of each presentation kind (same projection as the hero card). */
internal fun profileStatusLabelRes(kind: SpacePresentationKind): Int = when (kind) {
    SpacePresentationKind.Missing -> R.string.lz_home_profile_not_created
    SpacePresentationKind.Provisioning -> R.string.lz_home_tag_provisioning
    SpacePresentationKind.Inactive -> R.string.lz_home_profile_suspended
    SpacePresentationKind.Locked -> R.string.lz_home_tag_locked
    SpacePresentationKind.Ready -> R.string.lz_home_profile_ready
    SpacePresentationKind.Checking,
    SpacePresentationKind.Unavailable -> R.string.lz_home_tag_checking
    SpacePresentationKind.Orphan,
    SpacePresentationKind.Incomplete,
    SpacePresentationKind.BridgeUnavailable -> R.string.lz_home_tag_needsrepair
}

/** 概览卡标签行：与头像组同一截断口径（同取前 N 个），仅当总数超出展示数时才追加省略号。[separator] 取自当前语言。 */
internal fun overviewLabelsLine(labels: List<String>, cloneCount: Int, separator: String): String =
    labels.joinToString(separator) + if (cloneCount > labels.size) " …" else ""

// ---------------------------------------------------------------------------
// Pure UI model
// ---------------------------------------------------------------------------

data class HomeUiModel(
    val level: PrismLevel,
    val statusTitle: String,
    val statusBody: String,
    val tag: String,
    val mainCount: Int,
    /** Null while unknown: the space is not usable right now or its app list is incomplete. */
    val cloneCount: Int?,
    val primaryLabel: String,
    /** The shared primary action of the space state; the Home button executes it directly. */
    val primaryAction: SpaceAction,
    // Info-row fields and repair affordance.
    val capabilityText: String = "",
    val versionName: String = "",
    val androidText: String = "",
    val deviceText: String = "",
    val showRepair: Boolean = false,
    val profileOwnerLabel: String = "",
    // Pending installs (clone-preparation store): labels of apps awaiting in-space confirmation.
    val pendingInstallLabels: List<String> = emptyList(),
    // 前往安装 gate — same usability source as clone launch/uninstall.
    val installEntryEnabled: Boolean = true,
    val installEntryFailure: com.yzddmr6.prismspace.failure.Failure? = null,
    // 空间概览: first few clone packages (icons) + labels, and the latest transfer line.
    val overviewClonePkgs: List<String> = emptyList(),
    val overviewCloneLabels: List<String> = emptyList(),
    val recentTransferText: String? = null,
) {
    /** 状态安静原则: verified-healthy and no-valence states render as one quiet line, not a card. */
    val calm: Boolean get() = level == PrismLevel.Ok || level == PrismLevel.Neutral
}

// ---------------------------------------------------------------------------
// Pure mapper — Android-free, unit-testable.
// ---------------------------------------------------------------------------

internal fun mapHome(
    presentation: SpacePresentation,
    mainCount: Int,
    cloneCount: Int?,
    resolve: (Int) -> String,
    primary: KnownSpace? = null,
): HomeUiModel {
    val action = primaryAction(presentation, primary)
    // The card's one button is the shared primary action; its label is the Settings row's title.
    val label = spaceActionLabelRes(action)?.let(resolve).orEmpty()
    fun model(level: PrismLevel, title: Int, body: Int, tag: Int) = HomeUiModel(
        level = level,
        statusTitle = resolve(title),
        statusBody = resolve(body),
        tag = resolve(tag),
        mainCount = mainCount,
        cloneCount = cloneCount,
        primaryLabel = label,
        primaryAction = action,
    )
    return when (presentation.kind) {
        SpacePresentationKind.Ready -> model(PrismLevel.Ok, R.string.lz_home_status_normal_title, R.string.lz_home_status_normal_body, R.string.lz_home_tag_normal)
        SpacePresentationKind.Missing -> model(PrismLevel.Error, R.string.lz_home_status_notcreated_title, R.string.lz_home_status_notcreated_body, R.string.lz_home_tag_notcreated)
        // 进行中（配置中）是无偏向的瞬时状态——Neutral，不渲染为「需要注意」。
        SpacePresentationKind.Provisioning -> model(PrismLevel.Neutral, R.string.lz_home_status_provisioning_title, R.string.lz_home_status_provisioning_body, R.string.lz_home_tag_provisioning)
        SpacePresentationKind.Inactive -> model(PrismLevel.Warn, R.string.lz_home_status_suspended_title, R.string.lz_home_status_suspended_body, R.string.lz_home_tag_suspended)
        SpacePresentationKind.Locked -> model(PrismLevel.Warn, R.string.lz_home_status_locked_title, R.string.lz_home_status_locked_body, R.string.lz_home_tag_locked)
        // 检查中/未知统一归 Neutral：「不知道」不得染绿也不染黄。
        SpacePresentationKind.Checking,
        SpacePresentationKind.Unavailable -> model(PrismLevel.Neutral, R.string.lz_home_status_checking_title, R.string.lz_home_status_checking_body, R.string.lz_home_tag_checking)
        SpacePresentationKind.Orphan,
        SpacePresentationKind.Incomplete,
        SpacePresentationKind.BridgeUnavailable -> model(PrismLevel.Error, R.string.lz_home_status_needsrepair_title, R.string.lz_home_status_needsrepair_body, R.string.lz_home_tag_needsrepair)
    }
}

// ---------------------------------------------------------------------------
// Pure mapper that adds info-row fields and the repair flag.
// Wraps mapHome(); Android-free, unit-testable.
//   showRepair: true for every state with something to do (not ready, not checking)
// ---------------------------------------------------------------------------

internal fun mapHomeState(
    presentation: SpacePresentation,
    mainCount: Int,
    cloneCount: Int?,
    capabilityText: String,
    versionName: String,
    androidText: String,
    deviceText: String,
    profileOwnerLabel: String = "",
    resolve: (Int) -> String,
    primary: KnownSpace? = null,
): HomeUiModel {
    val base = mapHome(presentation, mainCount, cloneCount, resolve, primary)
    return base.copy(
        capabilityText    = capabilityText,
        versionName       = versionName,
        androidText       = androidText,
        deviceText        = deviceText,
        showRepair        = presentation.kind != SpacePresentationKind.Ready &&
            presentation.kind != SpacePresentationKind.Checking && presentation.kind != SpacePresentationKind.Unavailable,
        profileOwnerLabel = profileOwnerLabel,
    )
}

// ---------------------------------------------------------------------------
// ViewModel
// ---------------------------------------------------------------------------

class HomeViewModel(app: Application) : AndroidViewModel(app) {

    private val spaceRepo: SpaceRepository by lazy { SpaceRepositoryProvider.get(getApplication()) }
    private val stateRepo: SpaceStateRepository by lazy { SpaceStateRepository(getApplication()) }
    private val capRepo: CapabilityRepository by lazy { CapabilityRepositoryProvider.get(getApplication()) }

    /** Re-reads of the stores that do not notify (transfer ledger, pending installs) when the screen returns. */
    private val storeReads = MutableStateFlow(0)

    /**
     * Facts only, one writer: the space state source, the package lists, the selected mode and the
     * store re-reads, built off-main by mapLatest — a slower build for an older state can never land
     * after the build for the newer one.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val uiState: StateFlow<HomeUiModel?> = combine(
        stateRepo.state, capRepo.selectedMode, packageChanges(spaceRepo), storeReads,
    ) { snapshot, _, _, _ -> snapshot }
        .mapLatest { snapshot ->
            withContext(Dispatchers.IO) {
                when (snapshot) {
                    SpaceSnapshot.Loading, is SpaceSnapshot.Failed -> loadCheckingState()
                    is SpaceSnapshot.Loaded -> loadState(snapshot.state)
                }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _updateInfo = MutableStateFlow<UpdateInfo?>(null)
    val updateInfo: StateFlow<UpdateInfo?> = _updateInfo

    private val _pendingCrashReport = MutableStateFlow(false)
    val pendingCrashReport: StateFlow<Boolean> = _pendingCrashReport

    init {
        viewModelScope.launch {
            // Show the still-undismissed pending prompt instantly, then refresh silently in the
            // background (throttled; failures never surface and keep the pending prompt).
            _updateInfo.value = UpdateChecker.pendingPrompt(getApplication())
            val decision = UpdateChecker.check(getApplication(), force = false)
            if (decision is UpdateDecision.Prompt) _updateInfo.value = decision.info
        }
        viewModelScope.launch {
            _pendingCrashReport.value = withContext(Dispatchers.IO) {
                CrashMarker.pending(getApplication()) != null
            }
        }
    }

    /** Send the pending crash scene via the standard diagnostics export + system share sheet. */
    fun sendCrashReport() {
        val context: Context = getApplication()
        viewModelScope.launch {
            try {
                val subject = PrismLocale.wrap(context).getString(R.string.lz_setvm_report_subject)
                val (fileName, intent) = DiagnosticsExporter.buildShare(
                    context,
                    subject = subject,
                    attachedText = { name -> PrismLocale.wrap(context).getString(R.string.lz_setvm_report_attached, name) },
                )
                CrashMarker.clear(context)
                _pendingCrashReport.value = false
                DiagnosticsExporter.launchShare(context, subject, intent)
                DiagnosticLog.i(TAG, "pending crash report shared file=$fileName")
            } catch (e: Exception) {
                // Keep the marker: a failed share must not destroy the only crash scene copy.
                DiagnosticLog.e(TAG, "pending crash report share failed", e)
                _pendingCrashReport.value = false
                // The tap that closed the dialog gets its result: the share did not open.
                FailureCenter.report(
                    context,
                    Failure(FailureReason.DiagnosticsUnavailable, "diagnostics.crash_report", e.failureDetail()),
                    retry = FailureRetry(viewModelScope.coroutineContext.job, ::sendCrashReport),
                )
            }
        }
    }

    /** User declined: consume the marker and never prompt for this crash again. */
    fun dismissCrashReport() {
        CrashMarker.clear(getApplication())
        _pendingCrashReport.value = false
        DiagnosticLog.i(TAG, "pending crash report dismissed by user")
    }

    /** Dismiss the home update dialog: the same version never prompts again automatically. */
    /** 前往安装 on the pending-install card: the dual-space install entry. */
    fun openInstallEntry(activity: android.app.Activity) = com.yzddmr6.prismspace.prism.failure.openInstallEntry(activity)

    fun dismissUpdate() {
        _updateInfo.value?.let { UpdateChecker.markDismissed(getApplication(), it.version) }
        _updateInfo.value = null
    }

    /** Shown or back in front: one invalidation request to the state source, and a re-read of the stores. */
    fun refresh() {
        stateRepo.requestFromScreen("home")
        storeReads.update { it + 1 }
    }

    /** The hero card's button: the shared primary action, executed here (resume, unlock, reconnect,
     *  continue, create, retry); deleting opens the Settings space section with its plan. */
    fun runPrimaryAction(context: Context) {
        val action = uiState.value?.primaryAction ?: return
        SpaceActionRunner.run(context, action)
    }

    // -----------------------------------------------------------------------
    // Private helpers
    // -----------------------------------------------------------------------

    private fun loadState(state: SpaceState): HomeUiModel {
        val context: Context = getApplication()

        // Locale-aware string resolver — respects the user's chosen language (中/英),
        // even though these strings are built outside any @Composable.
        val resolve: (Int) -> String = { id -> PrismLocale.wrap(getApplication()).getString(id) }

        // Work-profile status flags used to derive the overview state.
        val profile = state.userId?.let(UserHandles::of)
        val profileOwner = profile != null && profile == Users.profile
		val running = runCatching {
			profile?.let { Users.isProfileRunning(context, it) } == true
		}.getOrDefault(false)
		val quietMode = runCatching {
			profile?.let { Users.isProfileQuietModeEnabled(context, it) } == true
		}.getOrDefault(false)

		val presentation = presentSpace(state)
        DiagnosticLog.onChange(
			TAG,
			"home_state",
			"home state profile=${profile?.toId() ?: Users.NULL_ID} " +
				"profileOwner=$profileOwner running=$running quietMode=$quietMode state=$state kind=${presentation.kind}",
		)

        // Counts — sourced via SpaceRepository (single source of truth; was: direct provider/Users)
        val mainCount = runCatching {
            spaceRepo.installedApps(spaceRepo.mainSpace())
                .count { app -> app.packageName != context.packageName && app.isInstalled && app.enabled }
        }.getOrElse { 0 }

        // Dual apps loaded once: the clone count, the overview avatar group and the pending-install
        // reconciliation all derive from this single query. Read only while the space is usable, and
        // only a complete list concludes anything (a fallback list has no count).
        val dualSpace = spaceRepo.dualSpace()
        val dualUsable = dualSpace != null && spaceRepo.usabilityOf(dualSpace) == SpaceUsability.Usable
        val dualSnapshot = if (profileOwner && dualUsable) {
            runCatching { spaceRepo.appsSnapshot(dualSpace!!) }.getOrNull()
        } else null
        val dualApps = dualSnapshot?.takeIf { it.complete }?.apps?.toList()
        val userClones = dualApps?.filter { app ->
            // Count user apps and system apps the profile policy enables by choice, not provisioned tools.
            app.isCountedClone(context.packageName)
        }
        val cloneCount = userClones?.size
        val overviewClones = userClones.orEmpty().sortedBy { it.label.toString().lowercase() }.take(5)

        // Pending installs of this space (entries carry its identity), minus what a complete list shows
        // installed. Rendering never writes the store: markers retire against a freshly read usable
        // profile (Space reload); a deleted space's markers no longer match the current identity.
        val installedInDual = dualApps?.mapTo(HashSet()) { it.packageName }.orEmpty()
        val pendingPkgs = runCatching {
            ClonePreparationStore.pendingPackages(context).filterNot { it in installedInDual }
        }.getOrElse { emptyList() }
        val pendingLabels = pendingPkgs.map { pkg ->
            runCatching { Apps.of(context).getAppName(pkg).toString() }.getOrDefault(pkg)
        }.sorted()

        // 前往安装 gate — the same usability source as clone launch/uninstall/continue-install.
        val dual = dualSpace
        val usability = dual?.let { spaceRepo.usabilityOf(it) } ?: SpaceUsability.NotProvisioned
        val installGate = spaceActionGate(usability, "space.open_install_entry")

        // Same row model as the Files page, so "Sent · Dual space" reads identically on both surfaces.
        val recentTransferText = runCatching {
            TransferLedger.load(context).firstOrNull()?.let { record ->
                transferRowModel(record, prismResolver(context), currentIsParent = true)
                    .let { model -> "${model.title} · ${model.summary}" }
            }
        }.getOrNull()

        // This row must describe the same canonical state as the hero card. In particular, a
        // half-provisioned profile exists even when its launcher marker is missing; the legacy
        // ownership lookup must not turn that into the contradictory label "Not created".
		val profileOwnerLabel = resolve(profileStatusLabelRes(presentation.kind))

        // Configured mode comes from the same source as Settings.
        val capabilityText = resolve(prismModeLabelRes(capRepo.selectedMode.value))

        // Version — Versions.name/code (Versions.java lines 9-17)
        val versionName = runCatching {
            val vn = com.yzddmr6.prismspace.util.Versions.name(context) ?: "?"
            val vc = com.yzddmr6.prismspace.util.Versions.code(context)
            "v$vn ($vc)"
        }.getOrElse { "v?" }

        // Android version and device
        val androidText = "${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})"
        val deviceText = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"

        return mapHomeState(
            presentation       = presentation,
            mainCount          = mainCount,
            cloneCount         = cloneCount,
            capabilityText     = capabilityText,
            versionName        = versionName,
            androidText        = androidText,
            deviceText         = deviceText,
            profileOwnerLabel  = profileOwnerLabel,
            resolve            = resolve,
            // The deletion plan's facts decide whether "delete and create again" can be offered.
            primary            = runCatching { currentSpaceCatalog(context).firstOrNull { it.category == SpaceCategory.Mine } }.getOrNull(),
        ).copy(
            pendingInstallLabels = pendingLabels,
            installEntryEnabled = installGate.enabled,
            installEntryFailure = installGate.failure,
            overviewClonePkgs = overviewClones.map { it.packageName },
            overviewCloneLabels = overviewClones.map { it.label.toString() },
            recentTransferText = recentTransferText,
        )
    }

    private fun loadCheckingState(): HomeUiModel {
        val context: Context = getApplication()
        val resolve: (Int) -> String = { id -> PrismLocale.wrap(context).getString(id) }
        return mapHomeState(
            presentation = SpacePresentation(SpacePresentationKind.Checking, state = null),
            mainCount = 0,
            cloneCount = null,
            capabilityText = resolve(prismModeLabelRes(capRepo.selectedMode.value)),
            versionName = runCatching {
                "v${com.yzddmr6.prismspace.util.Versions.name(context) ?: "?"} (${com.yzddmr6.prismspace.util.Versions.code(context)})"
            }.getOrDefault("v?"),
            androidText = "${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})",
            deviceText = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}",
            resolve = resolve,
        )
    }

}

private const val TAG = "Prism.HomeVM"
