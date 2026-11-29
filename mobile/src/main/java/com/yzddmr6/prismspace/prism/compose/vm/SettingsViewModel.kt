package com.yzddmr6.prismspace.prism.compose.vm

import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.failureDetail
import com.yzddmr6.prismspace.prism.failure.FailureCenter
import android.app.Application
import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.analytics.DiagnosticSection
import com.yzddmr6.prismspace.bridge.BridgeTargets
import com.yzddmr6.prismspace.controller.ClonePreparationStore
import com.yzddmr6.prismspace.controller.PrismAppControl
import com.yzddmr6.prismspace.prism.compose.space.countsAsUserClone
import com.yzddmr6.prismspace.prism.compose.space.isCountedClone
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.component.PrismLevel
import com.yzddmr6.prismspace.prism.compose.space.DeletionEvent
import com.yzddmr6.prismspace.prism.compose.space.DeletionFlow
import com.yzddmr6.prismspace.prism.compose.space.DeletionOutcome
import com.yzddmr6.prismspace.prism.compose.space.DeletionPrompt
import com.yzddmr6.prismspace.prism.compose.space.reduce
import com.yzddmr6.prismspace.prism.compose.space.DeletionPlan
import com.yzddmr6.prismspace.prism.compose.space.DeletionRoute
import com.yzddmr6.prismspace.prism.compose.space.InventoryResult
import com.yzddmr6.prismspace.prism.compose.space.KnownSpace
import com.yzddmr6.prismspace.prism.compose.space.OwnerFact
import com.yzddmr6.prismspace.prism.compose.space.SpaceAction
import com.yzddmr6.prismspace.prism.compose.space.SpaceActionRunner
import com.yzddmr6.prismspace.prism.compose.space.SpaceCategory
import com.yzddmr6.prismspace.prism.compose.space.SpaceDeletionCoordinator
import com.yzddmr6.prismspace.prism.compose.space.SpaceInventoryReader
import com.yzddmr6.prismspace.prism.compose.space.UserKind
import com.yzddmr6.prismspace.prism.compose.space.currentSpaceCatalog
import com.yzddmr6.prismspace.prism.compose.space.planDeletion
import com.yzddmr6.prismspace.prism.compose.space.ChannelSource
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedExecutorProvider
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedTransport
import com.yzddmr6.prismspace.prism.compose.space.SpaceRepository
import com.yzddmr6.prismspace.prism.compose.space.SpaceRepositoryProvider
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.prism.compose.space.SpaceStateRepository
import com.yzddmr6.prismspace.prism.compose.space.SpaceSnapshot
import com.yzddmr6.prismspace.prism.compose.space.presentSpace
import com.yzddmr6.prismspace.prism.compose.space.SpacePresentationKind
import com.yzddmr6.prismspace.prism.model.PrismRootStatus
import com.yzddmr6.prismspace.prism.model.PrismSettingsModeState
import com.yzddmr6.prismspace.prism.model.PrismShizukuAdbStatus
import com.yzddmr6.prismspace.prism.model.SettingsActionPlanner
import com.yzddmr6.prismspace.prism.service.ProfileEntryLauncher
import com.yzddmr6.prismspace.setup.SetupFlow
import com.yzddmr6.prismspace.util.Modules
import com.yzddmr6.prismspace.shuttle.ShuttleProvider
import com.yzddmr6.prismspace.util.PrismLocale
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.Users.Companion.toId
import com.yzddmr6.prismspace.util.UserHandles
import com.yzddmr6.prismspace.space.SpaceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

// ---------------------------------------------------------------------------
// Pure UI model — Android-free, fully unit-testable
// ---------------------------------------------------------------------------

/**
 * Per-mode row model with an active flag for Compose rendering.
 */
data class SettingsModeRow(
    val title: String,
    /** Why the mode cannot be selected now and how to get it; null when a tap selects it. */
    val unavailable: String?,
    val statusLabel: String,
    val isActive: Boolean,
)

data class SettingsUiModel(
    val modeTitle: String,
    val modeBody: String,
    val level: PrismLevel,
    val profileOwnerReady: Boolean,
    val normalMode: SettingsModeRow,
    val shizukuAdbMode: SettingsModeRow,
    val rootMode: SettingsModeRow,
    // Feedback message shown below the screen (e.g. snapshot result)
    val feedbackMessage: String? = null,
    val feedbackIsError: Boolean = false,
    val spaceFreezeState: SpaceFreezeState = SpaceFreezeState.Unknown,
    // Real aggregated dual-space usability (locked / bridge-down drive the 暂停所有分身 switch's
    // disabled reason) and the clone count used by the danger-zone delete confirmation.
    val spaceUsability: SpaceUsability = SpaceUsability.Unknown,
    /** null = not known (the space's package list is not readable now): no number is shown. */
    val cloneCount: Int? = null,
    // Single source of truth for which mode the user has selected
    val selectedMode: PrismMode = PrismMode.Normal,
    // Non-null when an update check found a newer release.
    val updateInfo: UpdateInfo? = null,
    // "My dual space": its state and the shared primary action (the same table as the Home button).
    val spaceAction: SpaceAction = SpaceAction.None,
    val spaceActionTitle: String = "",
    val spaceActionSummary: String = "",
    val spaceActionEnabled: Boolean = true,
    // Leftover spaces and other spaces (read-only), from public facts plus the latest inventory.
    val otherSpaces: List<KnownSpaceRow> = emptyList(),
    // 「检查全部空间」: offered only in Root / Shizuku mode, run only on the user's tap.
    val inventoryOffered: Boolean = false,
    val inventoryRunning: Boolean = false,
    // How the dual space would be deleted, decided before any confirmation is shown.
    val primaryDeletion: DeletionPlan = DeletionPlan.NotOffered,
    // The deletion interaction and the inventory run: overlaid from their own flows (see uiState).
    val deletionPrompt: DeletionPrompt? = null,
    val deleteFinalStep: Boolean = false,
    val deleting: Boolean = false,
) {
    val spaceSuspended: Boolean get() = spaceFreezeState == SpaceFreezeState.Frozen
}

// ---------------------------------------------------------------------------
// Pure mapper — maps raw flags + PrismSettingsModeState to SettingsUiModel.
// ---------------------------------------------------------------------------

/**
 * Pure mapper: given boolean flags, builds the SettingsUiModel.
 * selectedMode is the user's explicit choice.
 * Selection reflects persisted user intent; status text and capability availability reflect runtime facts.
 */
internal fun mapSettingsUiModel(
    profileOwner: Boolean,
    shizukuAuthorized: Boolean,
    modeState: PrismSettingsModeState,
    runtime: RuntimeCapabilitySnapshot,
    selectedMode: PrismMode = PrismMode.Normal,
    res: StringResolver,
): SettingsUiModel {
    val shizukuCapable = shizukuAuthorized && runtime.shizukuReady
    // Root is usable for the mode body only when it is ready and the user chose it. Readiness is
    // three-valued: an expired check (Unknown) is not "unavailable" and never raises the warning.
    val rootCapable: Boolean? = if (runtime.preferredMode != PrismMode.Root) false else when (runtime.rootReadiness) {
        is RootReadiness.ReadyUntil -> true
        RootReadiness.Unavailable -> false
        RootReadiness.Unknown -> null
    }
    val preferredReady: Boolean? = when (selectedMode) {
        PrismMode.Normal -> true
        PrismMode.Shizuku -> shizukuCapable
        PrismMode.Root -> rootCapable
    }
    val selectedTitle = when (selectedMode) {
        PrismMode.Normal -> modeState.normal.title
        PrismMode.Shizuku -> modeState.shizukuAdb.title
        PrismMode.Root -> modeState.root.title
    }
    val modeBody = when {
        !profileOwner -> res(R.string.lz_setvm_mode_body_not_created, emptyArray())
        preferredReady == false -> res(R.string.lz_setvm_mode_body_preference_unavailable, arrayOf(selectedTitle))
        selectedMode == PrismMode.Shizuku -> res(R.string.lz_setvm_mode_body_shizuku, emptyArray())
        selectedMode == PrismMode.Root -> res(R.string.lz_setvm_mode_body_root, emptyArray())
        else -> res(R.string.lz_setvm_mode_body_normal, emptyArray())
    }
    val level = when {
        !profileOwner -> PrismLevel.Error
        preferredReady == false -> PrismLevel.Warn
        else -> PrismLevel.Ok
    }

    return SettingsUiModel(
        modeTitle = res(R.string.lz_setvm_mode_title, emptyArray()),
        modeBody = modeBody,
        level = level,
        profileOwnerReady = profileOwner,
        normalMode = SettingsModeRow(
            title = modeState.normal.title,
            unavailable = modeState.normal.unavailable,
            statusLabel = modeState.normal.status,
            isActive = selectedMode == PrismMode.Normal,
        ),
        shizukuAdbMode = SettingsModeRow(
            title = modeState.shizukuAdb.title,
            unavailable = modeState.shizukuAdb.unavailable,
            statusLabel = modeState.shizukuAdb.status,
            isActive = selectedMode == PrismMode.Shizuku,
        ),
        rootMode = SettingsModeRow(
            title = modeState.root.title,
            unavailable = modeState.root.unavailable,
            statusLabel = modeState.root.status,
            isActive = selectedMode == PrismMode.Root,
        ),
        selectedMode = selectedMode,
        spaceActionTitle = if (profileOwner) {
            res(R.string.lz_set_repair_title, emptyArray())
        } else {
            res(R.string.lz_set_create_title, emptyArray())
        },
        spaceActionSummary = if (profileOwner) {
            res(R.string.lz_set_repair_summary, emptyArray())
        } else {
            res(R.string.lz_set_create_summary, emptyArray())
        },
    )
}

/**
 * The space catalogue is a parent-side fact: inside the managed profile there is nothing to look up
 * (and the owner-user accessors assert in debug builds), so the lookup is not called. Real lookup
 * failures degrade to no rows.
 */
internal fun <T> parentSideSpaces(
    isParentProfile: Boolean,
    lookup: () -> List<T>,
    onFailure: (Throwable) -> Unit = {},
): List<T> {
    if (!isParentProfile) return emptyList()
    return runCatching(lookup).onFailure(onFailure).getOrDefault(emptyList())
}

/** One leftover or other space row of the Settings space section. */
data class KnownSpaceRow(
    val userId: Int,
    val category: SpaceCategory,
    val title: String,
    val summary: String,
    /** A leftover in the deletable scope: it gets a clean-up button (the deletion plan decides how). */
    val cleanable: Boolean,
)

/** Leftover and other rows; facts are stated as known, an unknown fact is said to be unknown. */
internal fun spaceRows(
    catalog: List<KnownSpace>,
    mode: PrismMode,
    prismPackage: String,
    res: StringResolver,
    appLabel: (String) -> String,
): List<KnownSpaceRow> = catalog.filter { it.category != SpaceCategory.Mine }.map { space ->
    fun text(id: Int, vararg args: Any) = res(id, args)
    val owner = space.owner
    val facts = buildList {
        if (space.category == SpaceCategory.Other) add(text(spaceKindLabel(space.kind)))
        add(when {
            owner is OwnerFact.Package && owner.packageName == prismPackage -> text(R.string.lz_space_fact_owner_prism)
            owner is OwnerFact.Package -> text(R.string.lz_space_fact_owner_app, appLabel(owner.packageName))
            owner == OwnerFact.None -> text(R.string.lz_space_fact_owner_none)
            else -> text(R.string.lz_space_fact_owner_unknown)
        })
        if (space.disabled == true) add(text(R.string.lz_space_fact_disabled))
        if (space.partial) add(text(R.string.lz_space_fact_partial))
        if (!space.visible) add(text(R.string.lz_space_fact_invisible))
        if (space.category == SpaceCategory.Leftover && space.prismInstalled == true) add(text(R.string.lz_space_fact_prism_installed))
    }
    val hint = when {
        space.category == SpaceCategory.Leftover -> R.string.lz_set_leftover_hint
        space.kind == UserKind.Managed && owner is OwnerFact.Package && owner.packageName != prismPackage -> R.string.lz_set_other_owned_hint
        else -> R.string.lz_set_other_readonly_hint
    }
    KnownSpaceRow(
        userId = space.userId,
        category = space.category,
        title = text(if (space.category == SpaceCategory.Leftover) R.string.lz_set_leftover_title else R.string.lz_set_other_title, space.userId),
        summary = facts.joinToString(" · ") + "\n" + text(hint),
        cleanable = space.category == SpaceCategory.Leftover && planDeletion(space, mode) != DeletionPlan.NotOffered,
    )
}

private fun spaceKindLabel(kind: UserKind): Int = when (kind) {
    UserKind.Managed -> R.string.lz_space_kind_managed
    UserKind.Clone -> R.string.lz_space_kind_clone
    UserKind.Private -> R.string.lz_space_kind_private
    UserKind.OtherProfile -> R.string.lz_space_kind_other_profile
    UserKind.FullUser -> R.string.lz_space_kind_full
    UserKind.Unknown -> R.string.lz_space_kind_unknown
}

// ---------------------------------------------------------------------------
// ViewModel backing the Settings screen.
// ---------------------------------------------------------------------------

private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
private const val SHIZUKU_PERMISSION_REQUEST = 1601
private const val PRISM_PROBE_PACKAGE = "com.yzddmr6.prismprobe"
private const val PRISM_PROBE_NAME = "PrismProbe"
private const val SHIZUKU_NAME = "Shizuku"
private const val SUSPEND_OPERATION = "space.set_all_frozen"
private const val DELETE_OPERATION = "space.delete"

/** Centralized PrismSpace repository URL. */
const val PRISM_RELEASES_URL = "https://github.com/yzddmr6/PrismSpace"

class SettingsViewModel(app: Application) : AndroidViewModel(app) {

    private val spaceRepo: SpaceRepository by lazy { SpaceRepositoryProvider.get(getApplication()) }
    private val stateRepo: SpaceStateRepository by lazy { SpaceStateRepository(getApplication()) }
    private val capRepo: CapabilityRepository by lazy { CapabilityRepositoryProvider.get(getApplication()) }

    /** Rebuilt from fact snapshots; never carries user-interaction state (see [deletion], [inventoryRunning]). */
    private val _uiState = MutableStateFlow<SettingsUiModel?>(null)
    /** Written only by the user-action methods, so an overlapping snapshot rebuild cannot restore an old value. */
    private val deletion = MutableStateFlow(DeletionFlow.Idle)
    private val inventoryRunning = MutableStateFlow(false)
    val uiState: StateFlow<SettingsUiModel?> = combine(_uiState, deletion, inventoryRunning) { model, flow, inventory ->
        model?.copy(deletionPrompt = flow.prompt, deleteFinalStep = flow.finalStep, deleting = flow.deleting, inventoryRunning = inventory)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private fun onDeletion(event: DeletionEvent) {
        val before = deletion.value
        val after = before.reduce(event)
        deletion.value = after
        if (before != after) DiagnosticLog.i(TAG, "delete flow event=${event.javaClass.simpleName} prompt=${after.prompt?.route} final=${after.finalStep} deleting=${after.deleting}")
    }

    // Selected mode is owned by CapabilityRepository and shared with Home.
    val selectedMode: StateFlow<PrismMode> get() = capRepo.selectedMode

    init {
        viewModelScope.launch {
            stateRepo.state.collectLatest { snapshot ->
                when (snapshot) {
                    SpaceSnapshot.Loading -> _uiState.value = null
                    is SpaceSnapshot.Failed -> {
                        _uiState.value = withContext(Dispatchers.IO) { buildUnavailableUiModel(snapshot) }
                    }
                    is SpaceSnapshot.Loaded -> {
                        _uiState.value = withContext(Dispatchers.IO) { buildUiModel(snapshot.state) }
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------------------
    // Capability refresh
    // ---------------------------------------------------------------------------

    fun refreshCapabilities() {
        viewModelScope.launch {
            stateRepo.refresh("settings_explicit")
            val state = (stateRepo.state.value as? SpaceSnapshot.Loaded)?.state ?: return@launch
            _uiState.value = withContext(Dispatchers.IO) { buildUiModel(state) }
        }
    }

    // ---------------------------------------------------------------------------
    // Shizuku action handling
    // ---------------------------------------------------------------------------

    /**
     * Calls SettingsActionPlanner.shizukuAction and dispatches:
     *   OpenManager → launches Shizuku manager app
     *   RequestPermission → Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST)
     *   Refresh → refreshCapabilities()
     */
    fun handleShizukuAction() {
        val available = isShizukuAvailable()
        val authorized = isShizukuAuthorized()
        val action = SettingsActionPlanner.shizukuAction(available, authorized)
        when (action) {
            com.yzddmr6.prismspace.prism.model.ShizukuSettingsAction.OpenManager -> openShizukuManager()
            com.yzddmr6.prismspace.prism.model.ShizukuSettingsAction.RequestPermission -> requestShizukuPermission()
            com.yzddmr6.prismspace.prism.model.ShizukuSettingsAction.Refresh -> refreshCapabilities()
        }
    }

    // ---------------------------------------------------------------------------
    // Normal mode is always selectable.
    // ---------------------------------------------------------------------------
    fun setNormalMode() {
        capRepo.setSelectedMode(PrismMode.Normal)
        setFeedback(str(R.string.lz_setvm_switched_normal), isError = false)
        refreshCapabilities()
    }

    // ---------------------------------------------------------------------------
    // If Shizuku is authorized, set selected mode to Shizuku via CapabilityRepository
    // and emits success feedback; otherwise keeps current mode + emits error feedback.
    // Returns true if authorized (used by ModeGuideSheet button).
    // ---------------------------------------------------------------------------
    /**
     * 检查更新: query the GitHub Releases API for the latest release, compare its tag_name to the
     * installed versionName, and surface the update dialog (notes + release page) when newer.
     * The manual check always runs; the automatic home-page check shares the same UpdateChecker.
     */
    fun checkForUpdate() {
        setFeedback(str(R.string.lz_setvm_update_checking), isError = false)
        viewModelScope.launch {
            when (val decision = UpdateChecker.check(getApplication(), force = true)) {
                is UpdateDecision.Prompt ->
                    _uiState.value = _uiState.value?.copy(updateInfo = decision.info)
                UpdateDecision.NoPrompt ->
                    setFeedback(str(R.string.lz_setvm_update_latest, UpdateChecker.currentVersion(getApplication())), isError = false)
                UpdateDecision.Unavailable ->
                    reportFailure(Failure(FailureReason.UpdateCheckFailed, "settings.check_update"), retry = ::checkForUpdate)
            }
        }
    }

    /** Dismiss the update dialog (用户点「稍后」): the same version never prompts again automatically. */
    fun dismissUpdate() {
        _uiState.value?.updateInfo?.let { UpdateChecker.markDismissed(getApplication(), it.version) }
        _uiState.value = _uiState.value?.copy(updateInfo = null)
    }

    fun checkShizuku(): Boolean {
        val authorized = isShizukuAuthorized()
        if (authorized) {
            capRepo.markShizukuReady()
            capRepo.setSelectedMode(PrismMode.Shizuku)
            setFeedback(str(R.string.lz_setvm_shizuku_connected), isError = false)
            refreshCapabilities()
        } else if (isShizukuAvailable()) {
            // Running but not authorized: the 「Shizuku 模式」 tap names its channel, so the permission
            // request is awaited and a grant selects the mode at once (no second tap).
            viewModelScope.launch {
                val resolution = PrivilegedExecutorProvider.get(getApplication())
                    .resolve(ChannelSource.Button(PrivilegedTransport.SHIZUKU))
                if (resolution is PrivilegedResolution.Ready) {
                    capRepo.setSelectedMode(PrismMode.Shizuku)
                    setFeedback(str(R.string.lz_setvm_shizuku_connected), isError = false)
                } else {
                    val reason = (resolution as? PrivilegedResolution.Unavailable)?.reason?.failure ?: FailureReason.ShizukuNotAuthorized
                    reportFailure(Failure(reason, "settings.request_shizuku_permission", "resolution=$resolution"))
                }
                refreshCapabilities()
            }
        } else {
            // Not running: the mode sheet is the user-facing Shizuku setup entry (opens the manager).
            handleShizukuAction()
        }
        return authorized
    }

    // ---------------------------------------------------------------------------
    // Root detection/request flow: the 「授权 Root」 button names its channel, so it resolves su
    // through the single privileged entry (the one Root criterion; readiness is updated there).
    // ---------------------------------------------------------------------------
    // If root is granted, set selected mode to Root via CapabilityRepository + success feedback;
    // otherwise keeps current mode + error feedback. Never marks Root active unless granted.
    fun requestRoot() {
        viewModelScope.launch {
            setFeedback(str(R.string.lz_setvm_root_requesting), isError = false)
            val resolution = PrivilegedExecutorProvider.get(getApplication())
                .resolve(ChannelSource.Button(PrivilegedTransport.SU))
            if (resolution is PrivilegedResolution.Ready) {
                capRepo.setSelectedMode(PrismMode.Root)
                setFeedback(str(R.string.lz_setvm_root_granted), isError = false)
            } else {
                // Keep current mode unchanged — do NOT switch to Root on failure
                val reason = (resolution as? PrivilegedResolution.Unavailable)?.reason?.failure ?: FailureReason.RootDenied
                reportFailure(Failure(reason, "settings.request_root", "resolution=$resolution"))
            }
            refreshCapabilities()
        }
    }

    // ---------------------------------------------------------------------------
    // Freeze or unfreeze every user-facing app in the dual space.
    // The package list is sourced via SpaceRepository.
    // ---------------------------------------------------------------------------
    fun suspendSpace(suspend: Boolean) {
        viewModelScope.launch {
            val context: Context = getApplication()
            val result: SuspendResult = withContext(Dispatchers.IO) {
                try {
                    val dual = spaceRepo.dualSpace() ?: return@withContext SuspendResult.NoSpace
                    // Only the user's cloned apps participate in a space freeze.
                    // Exclude (a) system apps auto-provisioned into the work profile
                    // (settings/dialer/Play/files/…) — infrastructure DPM refuses to
                    // suspend, and (b) PrismSpace itself — the profile owner can't suspend
                    // its own admin package.
                    val self = context.packageName
                    // Operate on the user's 分身 only — same definition as the Space tab / count:
                    // third-party clones plus system apps the profile policy enables by choice.
                    // Only a complete list defines the scope: a fallback would leave clones out and still report success.
                    val snapshot = spaceRepo.appsSnapshot(dual)
                    if (!snapshot.complete) return@withContext SuspendResult.ListIncomplete
                    val apps = snapshot.apps
                        .filter { it.countsAsUserClone(self) }
                        .toList()
                    if (apps.isEmpty()) return@withContext SuspendResult.NoApps
                    // 冻结整个空间 uses the same profile-owner freeze path as per-app 冻结,
                    // keeping badges and recovery behavior consistent.
                    val failed = PrismAppControl.setSpaceFrozen(apps, suspend)
                    when {
                        failed == null -> SuspendResult.Reported         // the bridge failure is already presented
                        failed.isEmpty() -> SuspendResult.Ok
                        failed.size >= apps.size -> SuspendResult.AllFail  // nothing succeeded
                        else -> SuspendResult.PartialFail(failed.size)
                    }
                } catch (e: Exception) { SuspendResult.Error(e.failureDetail()) }
            }
            when (result) {
                SuspendResult.Ok -> {
                    setFeedback(
                        if (suspend) str(R.string.lz_setvm_space_suspended)
                        else str(R.string.lz_setvm_space_resumed),
                        isError = false,
                    )
                }
                SuspendResult.NoSpace -> reportFailure(Failure(FailureReason.SpaceMissing, SUSPEND_OPERATION))
                SuspendResult.Reported -> Unit
                SuspendResult.ListIncomplete -> reportFailure(Failure(FailureReason.SpaceStateUnknown, SUSPEND_OPERATION, "clone list incomplete suspend=$suspend"))
                // Nothing to act on is not a failure.
                SuspendResult.NoApps -> setFeedback(
                    if (suspend) str(R.string.lz_setvm_no_apps_to_suspend)
                    else str(R.string.lz_setvm_no_apps_to_resume), isError = false)
                // The device policy refused every clone.
                SuspendResult.AllFail -> reportFailure(
                    Failure(FailureReason.FreezeRejectedBySystem, SUSPEND_OPERATION, "all clones refused suspend=$suspend"),
                    subject = str(R.string.lz_setvm_subject_all_clones),
                )
                is SuspendResult.PartialFail -> setFeedback(
                    if (suspend) str(R.string.lz_setvm_partial_fail_suspend, result.count)
                    else str(R.string.lz_setvm_partial_fail_resume, result.count), isError = true)
                is SuspendResult.Error -> reportFailure(Failure(FailureReason.Unexpected, SUSPEND_OPERATION, result.detail))
            }
            refreshCapabilities()
        }
    }

    private sealed class SuspendResult {
        object Ok : SuspendResult()
        object NoSpace : SuspendResult()
        object Reported : SuspendResult()
        object NoApps : SuspendResult()
        /** The space's list could not be read completely: nothing was performed. */
        object ListIncomplete : SuspendResult()
        object AllFail : SuspendResult()
        data class PartialFail(val count: Int) : SuspendResult()
        data class Error(val detail: String) : SuspendResult()
    }

    // ---------------------------------------------------------------------------
    // The space section: the primary action, the inventory and the deletion ladder.
    // ---------------------------------------------------------------------------

    /** The "my dual space" row: the shared executor runs the primary action of the fresh state. */
    fun runPrimaryAction(context: Context) {
        SpaceActionRunner.run(context, _uiState.value?.spaceAction)
    }

    /** 「检查全部空间」: only on this tap, in Root / Shizuku mode, through the selected mode's channel. */
    fun checkAllSpaces() {
        val current = _uiState.value ?: return
        if (inventoryRunning.value || !current.inventoryOffered) return
        inventoryRunning.value = true
        viewModelScope.launch {
            when (val result = SpaceInventoryReader.read(getApplication())) {
                is InventoryResult.Read -> {
                    // New owner facts may change the primary's action (e.g. a half-created space).
                    stateRepo.refresh("inventory")
                    val catalog = withContext(Dispatchers.IO) { currentSpaceCatalog(getApplication()) }
                    setFeedback(
                        str(R.string.lz_set_inventory_done,
                            catalog.count { it.category == SpaceCategory.Leftover },
                            catalog.count { it.category == SpaceCategory.Other }),
                        isError = false,
                    )
                }
                is InventoryResult.Failed -> reportFailure(result.failure)
            }
            inventoryRunning.value = false
            refreshCapabilities()
        }
    }

    /**
     * Starts deleting a space ([userId] null = the dual space): fresh facts, then the plan, and only
     * then the route's own presentation — the destructive two-step confirmation for routes that
     * delete on confirmation, the in-space sheet, or the system-settings failure. Out-of-scope
     * targets get nothing.
     */
    fun requestDeletion(userId: Int?, recreateAfter: Boolean = false) {
        if (deletion.value.deleting) return
        viewModelScope.launch {
            if (!stateRepo.refresh("settings_delete_plan")) {
                reportFailure(Failure(FailureReason.SpaceStateUnknown, DELETE_OPERATION, "refresh failed"))
                return@launch
            }
            val catalog = withContext(Dispatchers.IO) { currentSpaceCatalog(getApplication()) }
            val target = catalog.firstOrNull { if (userId == null) it.category == SpaceCategory.Mine else it.userId == userId }
            if (target == null) {
                reportFailure(Failure(FailureReason.SpaceMissing, DELETE_OPERATION, "no target user=$userId"))
                return@launch
            }
            val plan = planDeletion(target, capRepo.selectedMode.value)
            DiagnosticLog.i(TAG, "delete plan user=${target.userId} category=${target.category} scope=${target.scope} plan=$plan")
            when (plan) {
                DeletionPlan.NotOffered -> Unit
                is DeletionPlan.Use -> presentDeletion(target, plan.route, recreateAfter, previous = null)
            }
        }
    }

    private fun presentDeletion(target: KnownSpace, route: DeletionRoute, recreateAfter: Boolean, previous: Failure?) {
        previous?.let { reportFailure(it) }
        if (route == DeletionRoute.SystemSettings) {
            onDeletion(DeletionEvent.Dismiss)
            reportFailure(Failure(FailureReason.DeleteNeedsSystemSettings, DELETE_OPERATION, "route=system_settings scope=${target.scope}", target.userId))
            return
        }
        onDeletion(DeletionEvent.Planned(DeletionPrompt(target, route, recreateAfter)))
    }

    /** First confirmation accepted: show the final one. */
    fun continueDeletion() = onDeletion(DeletionEvent.Continue)

    /** Cancelled, dismissed, or the Settings screen left: the prompt is gone for good. */
    fun dismissDeletion() = onDeletion(DeletionEvent.Dismiss)

    /** Route 3: open PrismSpace inside the target space, where the user confirms the deletion. */
    fun openDeletionInSpace() {
        val prompt = deletion.value.prompt ?: return
        dismissDeletion()
        val opened = ProfileEntryLauncher.start(getApplication(), UserHandles.of(prompt.target.userId))
        if (!opened) reportFailure(Failure(FailureReason.SpaceEntryUnreachable, DELETE_OPERATION, "route=inside entry did not start", prompt.target.userId))
    }

    /**
     * The user confirmed a route that deletes now: the deletion ladder runs from that plan. Success
     * is reported only after the main space confirmed the user is gone; a route that removed nothing
     * re-plans into the next applicable route's presentation.
     */
    fun deleteDualSpace(activity: Activity?) {
        val prompt = deletion.value.prompt ?: return
        onDeletion(DeletionEvent.Confirm)
        if (!deletion.value.deleting) return
        viewModelScope.launch {
            val outcome = try {
                SpaceDeletionCoordinator.delete(getApplication(), prompt.target, capRepo.selectedMode.value)
            } finally {
                onDeletion(DeletionEvent.Finished)
            }
            when (outcome) {
                DeletionOutcome.Deleted -> {
                    // Pending-install markers target a space that no longer exists — clear them so the
                    // home todo card and the main-space rows stop offering 待安装 for a deleted space.
                    if (prompt.target.category == SpaceCategory.Mine) ClonePreparationStore.clear(getApplication())
                    setFeedback(str(R.string.lz_vm_delete_success), isError = false)
                    if (prompt.recreateAfter) SetupFlow.open(activity ?: getApplication())
                }
                is DeletionOutcome.Failed -> reportFailure(outcome.failure)
                is DeletionOutcome.InsideSpace -> presentDeletion(prompt.target, DeletionRoute.InsideSpace, prompt.recreateAfter, outcome.previous)
                is DeletionOutcome.SystemSettings -> presentDeletion(prompt.target, DeletionRoute.SystemSettings, prompt.recreateAfter, outcome.previous)
            }
            refreshCapabilities()
        }
    }

    fun exportLogs(context: Context) {
        viewModelScope.launch {
            setFeedback(str(R.string.lz_setvm_sharing_report), isError = false)
            try {
                val (fileName, intent) = DiagnosticsExporter.buildShare(
                    context,
                    subject = str(R.string.lz_setvm_report_subject),
                    attachedText = { name -> str(R.string.lz_setvm_report_attached, name) },
                )
                DiagnosticsExporter.launchShare(context, str(R.string.lz_setvm_report_subject), intent)
                DiagnosticLog.i(TAG, "diagnostic export share sheet opened file=$fileName")
            } catch (e: Exception) {
                reportFailure(Failure(FailureReason.DiagnosticsUnavailable, "diagnostics.export", e.failureDetail()), retry = { exportLogs(context) })
            }
        }
    }

    // ---------------------------------------------------------------------------
    // PrismProbe launcher.
    // ---------------------------------------------------------------------------

    fun runProbe(context: Context) {
        val intent = context.packageManager.getLaunchIntentForPackage(PRISM_PROBE_PACKAGE)
        if (intent == null) {
            reportFailure(Failure(FailureReason.ExternalAppUnavailable, "settings.open_probe", "not installed"), subject = PRISM_PROBE_NAME)
            return
        }
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: RuntimeException) {
            reportFailure(Failure(FailureReason.ExternalAppUnavailable, "settings.open_probe", e.failureDetail()), subject = PRISM_PROBE_NAME)
        }
    }

    // ---------------------------------------------------------------------------
    // Private helpers
    // ---------------------------------------------------------------------------

    private fun buildUiModel(spaceState: SpaceState): SettingsUiModel {
        val context: Context = getApplication()
        val presentation = presentSpace(spaceState)
        val shizukuAvailable = isShizukuAvailable()
        val runtime = capRepo.runtimeSnapshot()
        val shizukuAuthorized = runtime.shizukuReady
        val profileOwner = presentation.hasProfile && presentation.kind != SpacePresentationKind.Orphan
        DiagnosticLog.onChange(
            TAG,
            "settings_state",
            "settings state profile=${Users.profile?.toId() ?: Users.NULL_ID} " +
                "profileOwner=$profileOwner state=$spaceState " +
                "shizukuAvailable=$shizukuAvailable shizukuAuthorized=$shizukuAuthorized",
        )

        val modeState = PrismSettingsModeState.from(
            shizuku = when {
                shizukuAuthorized -> PrismShizukuAdbStatus.Ready
                shizukuAvailable -> PrismShizukuAdbStatus.WaitingAuthorization
                else -> PrismShizukuAdbStatus.NotRunning
            },
            root = when (runtime.rootReadiness) {
                is RootReadiness.ReadyUntil -> if (runtime.preferredMode == PrismMode.Root) {
                    PrismRootStatus.Enabled
                } else PrismRootStatus.AvailableButDisabled
                RootReadiness.Unknown -> PrismRootStatus.NotDetected
                RootReadiness.Unavailable -> PrismRootStatus.Unavailable
            },
            res = prismResolver(context),
        )

        val current = _uiState.value
        // Pass the configured mode so isActive always reflects the user's choice.
        val result = mapSettingsUiModel(
            profileOwner = profileOwner,
            shizukuAuthorized = shizukuAuthorized,
            modeState = modeState,
            runtime = runtime,
            selectedMode = runtime.preferredMode,
            res = prismResolver(getApplication()),
        )
        val freezeState = observeSpaceFreezeState(context, presentation.kind)
        val mode = capRepo.selectedMode.value
        val catalog = parentSideSpaces(
            isParentProfile = Users.isParentProfile(),
            lookup = { currentSpaceCatalog(context) },
            onFailure = { DiagnosticLog.w(TAG, "space catalogue unavailable", it) },
        )
        val spaceAction = settingsSpaceAction(
            presentation,
            prismResolver(context),
            isMiui = com.yzddmr6.prismspace.util.RomVariants.isMiui(),
            primary = catalog.firstOrNull { it.category == SpaceCategory.Mine },
            appLabel = { ownerAppLabel(context, it) },
        )
        val dual = spaceRepo.dualSpace()
        val usability = dual?.let { spaceRepo.usabilityOf(it) } ?: SpaceUsability.NotProvisioned
        // The same 分身 rule as Home; known only while the space's package list can be read (usable),
        // otherwise the list is empty for lack of access, not for lack of clones.
        val cloneCount = if (dual == null || usability != SpaceUsability.Usable) null else runCatching {
            spaceRepo.appsSnapshot(dual).takeIf { it.complete }?.apps?.count { it.isCountedClone(context.packageName) }
        }.getOrNull()
        return result.copy(
            feedbackMessage = current?.feedbackMessage,
            feedbackIsError = current?.feedbackIsError ?: false,
            spaceFreezeState = freezeState,
            spaceUsability = usability,
            cloneCount = cloneCount,
            spaceAction = spaceAction.action,
            spaceActionTitle = spaceAction.title,
            spaceActionSummary = spaceAction.summary,
            spaceActionEnabled = spaceAction.enabled,
            otherSpaces = spaceRows(catalog, mode, Modules.MODULE_ENGINE, prismResolver(context)) { ownerAppLabel(context, it) },
            inventoryOffered = mode != PrismMode.Normal,
            primaryDeletion = catalog.firstOrNull { it.category == SpaceCategory.Mine }?.let { planDeletion(it, mode) } ?: DeletionPlan.NotOffered,
        )
    }

    private fun observeSpaceFreezeState(context: Context, kind: SpacePresentationKind): SpaceFreezeState {
        if (kind != SpacePresentationKind.Ready) return SpaceFreezeState.Unknown
        return runCatching {
            val dual = spaceRepo.dualSpace() ?: return@runCatching SpaceFreezeState.Unknown
            val self = context.packageName
            val snapshot = spaceRepo.appsSnapshot(dual)
            if (!snapshot.complete) return@runCatching SpaceFreezeState.Unknown
            val facts = snapshot.apps
                .filter { it.countsAsUserClone(self) }
                .map { AppFreezeFact(it.isHidden, it.isSuspended) }
            aggregateSpaceFreeze(facts)
        }.getOrElse {
            DiagnosticLog.w(TAG, "whole-space freeze observation failed", it)
            SpaceFreezeState.Unknown
        }
    }

    private fun buildUnavailableUiModel(snapshot: SpaceSnapshot.Failed): SettingsUiModel {
        val base = buildUiModel(snapshot.lastKnown ?: SpaceState.NoProfile)
        return base.copy(
            modeBody = str(R.string.lz_setvm_state_refresh_failed),
            // 读取失败且无可用快照：无法判定好坏，呈现为 Neutral（不阻断、不渲染为正常）。
            level = PrismLevel.Neutral,
            profileOwnerReady = false,
            spaceFreezeState = SpaceFreezeState.Unknown,
            spaceAction = SpaceAction.Retry,
            spaceActionTitle = str(R.string.lz_set_state_unavailable_title),
            spaceActionSummary = str(R.string.lz_set_retry_summary),
            spaceActionEnabled = true,
            primaryDeletion = DeletionPlan.NotOffered,
        )
    }

    // Launch the Shizuku manager if installed.
    private fun openShizukuManager() {
        val context: Context = getApplication()
        val intent = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
        if (intent == null) {
            reportFailure(Failure(FailureReason.ExternalAppUnavailable, "settings.open_shizuku", "not installed"), subject = SHIZUKU_NAME)
            return
        }
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: android.content.ActivityNotFoundException) {
            reportFailure(Failure(FailureReason.ExternalAppUnavailable, "settings.open_shizuku", e.failureDetail()), subject = SHIZUKU_NAME)
        }
    }

    // Request Shizuku permission in-process.
    private fun requestShizukuPermission() {
        try {
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST)
            setFeedback(str(R.string.lz_setvm_shizuku_permission_requested), isError = false)
        } catch (e: RuntimeException) {
            // The request itself did not reach Shizuku's service.
            reportFailure(Failure(FailureReason.ShizukuNoResponse, "settings.request_shizuku_permission", e.failureDetail()))
        }
    }

    /** Clears the feedback message after it has been shown (called by the UI layer). */
    fun clearFeedback() {
        val current = _uiState.value ?: return
        _uiState.value = current.copy(feedbackMessage = null, feedbackIsError = false)
    }

    /** Locale-aware string resolution following the user's in-app language override. */
    private fun str(resId: Int, vararg args: Any): String =
        PrismLocale.wrap(getApplication()).getString(resId, *args)

    /** Failures go through the one presenter and its persistent carrier; [setFeedback] is for progress and success. */
    private fun reportFailure(failure: Failure, subject: String? = null, retry: (() -> Unit)? = null) {
        FailureCenter.report(getApplication(), failure, subject, retry = retry)
    }

    private fun setFeedback(message: String, isError: Boolean) {
        val current = _uiState.value
        if (current != null) {
            _uiState.value = current.copy(feedbackMessage = message, feedbackIsError = isError)
        } else {
            // state not yet loaded; create a minimal placeholder — level Neutral, never green
            // for an unknown state.
            _uiState.value = SettingsUiModel(
                modeTitle = "", modeBody = "", level = PrismLevel.Neutral,
                profileOwnerReady = false,
                normalMode = SettingsModeRow("", null, "", false),
                shizukuAdbMode = SettingsModeRow("", null, "", false),
                rootMode = SettingsModeRow("", null, "", false),
                feedbackMessage = message,
                feedbackIsError = isError,
                selectedMode = capRepo.selectedMode.value,
            )
        }
        AppFeedbackBus.emit(ActionFeedback(message, isError))
    }

    private fun isShizukuAvailable(): Boolean = ShizukuUtil.isAvailable()

    private fun isShizukuAuthorized(): Boolean = ShizukuUtil.isAuthorized()
}

private const val TAG = "Prism.SettingsVM"
