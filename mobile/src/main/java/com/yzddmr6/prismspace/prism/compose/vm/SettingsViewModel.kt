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
import android.os.Build
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.analytics.DiagnosticSection
import com.yzddmr6.prismspace.bridge.BridgeTargets
import com.yzddmr6.prismspace.controller.ClonePreparationStore
import com.yzddmr6.prismspace.controller.PrismAppControl
import com.yzddmr6.prismspace.prism.compose.space.countsAsUserClone
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.component.PrismLevel
import com.yzddmr6.prismspace.prism.compose.space.BridgeHealthRepository
import com.yzddmr6.prismspace.prism.compose.space.DeleteSpaceResult
import com.yzddmr6.prismspace.prism.compose.space.SpaceDeletionCoordinator
import com.yzddmr6.prismspace.prism.compose.space.DUAL_SPACE_ID
import com.yzddmr6.prismspace.prism.compose.space.PrismSpace
import com.yzddmr6.prismspace.prism.compose.space.PrismSpaceKind
import com.yzddmr6.prismspace.prism.compose.space.ChannelSource
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedExecutorProvider
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedTransport
import com.yzddmr6.prismspace.prism.compose.space.SpaceRepository
import com.yzddmr6.prismspace.prism.compose.space.SpaceRepositoryProvider
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.prism.compose.space.SpaceRecoveryPlan
import com.yzddmr6.prismspace.prism.compose.space.SpaceStateRepository
import com.yzddmr6.prismspace.prism.compose.space.SpaceSnapshot
import com.yzddmr6.prismspace.prism.compose.space.recoveryPlan
import com.yzddmr6.prismspace.prism.compose.space.presentSpace
import com.yzddmr6.prismspace.prism.compose.space.SpacePresentationKind
import com.yzddmr6.prismspace.prism.model.PrismRootStatus
import com.yzddmr6.prismspace.prism.model.PrismSettingsModeState
import com.yzddmr6.prismspace.prism.model.PrismShizukuAdbStatus
import com.yzddmr6.prismspace.prism.model.SettingsActionPlanner
import com.yzddmr6.prismspace.prism.service.ProfileEntryLauncher
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.prism.service.ProfileRecoveryService
import com.yzddmr6.prismspace.setup.PrismSetup
import com.yzddmr6.prismspace.setup.SetupFlow
import com.yzddmr6.prismspace.shuttle.ShuttleProvider
import com.yzddmr6.prismspace.util.PrismLocale
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.Users.Companion.toId
import com.yzddmr6.prismspace.util.UserHandles
import com.yzddmr6.prismspace.space.SpaceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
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
    val summary: String,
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
    val cloneCount: Int = 0,
    // Single source of truth for which mode the user has selected
    val selectedMode: PrismMode = PrismMode.Normal,
    // Non-null when an update check found a newer release.
    val updateInfo: UpdateInfo? = null,
    val spaceActionTitle: String = "",
    val spaceActionSummary: String = "",
    val spaceActionNeedsConfirmation: Boolean = true,
    val spaceActionEnabled: Boolean = true,
    // Leftover spaces: every profile with PrismSpace evidence except the primary (diagnostic row only).
    val leftoverProfileIds: List<Int> = emptyList(),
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
    leftoverProfileIds: List<Int> = emptyList(),
): SettingsUiModel {
    val shizukuCapable = shizukuAuthorized && runtime.shizukuReady
    // Root is usable for the mode body only when it is ready and the user chose it.
    val rootCapable = runtime.rootReady && runtime.preferredMode == PrismMode.Root
    val preferredReady = when (selectedMode) {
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
        !preferredReady -> res(R.string.lz_setvm_mode_body_preference_unavailable, arrayOf(selectedTitle))
        selectedMode == PrismMode.Shizuku -> res(R.string.lz_setvm_mode_body_shizuku, emptyArray())
        selectedMode == PrismMode.Root -> res(R.string.lz_setvm_mode_body_root, emptyArray())
        else -> res(R.string.lz_setvm_mode_body_normal, emptyArray())
    }
    val level = when {
        !profileOwner -> PrismLevel.Error
        !preferredReady -> PrismLevel.Warn
        else -> PrismLevel.Ok
    }

    return SettingsUiModel(
        modeTitle = res(R.string.lz_setvm_mode_title, emptyArray()),
        modeBody = modeBody,
        level = level,
        profileOwnerReady = profileOwner,
        normalMode = SettingsModeRow(
            title = modeState.normal.title,
            summary = modeState.normal.summary,
            statusLabel = modeState.normal.status,
            isActive = selectedMode == PrismMode.Normal,
        ),
        shizukuAdbMode = SettingsModeRow(
            title = modeState.shizukuAdb.title,
            summary = modeState.shizukuAdb.summary,
            statusLabel = modeState.shizukuAdb.status,
            isActive = selectedMode == PrismMode.Shizuku,
        ),
        rootMode = SettingsModeRow(
            title = modeState.root.title,
            summary = modeState.root.summary,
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
        spaceActionNeedsConfirmation = profileOwner,
        leftoverProfileIds = leftoverProfileIds,
    )
}

/**
 * Leftover spaces are a parent-side ownership fact: inside the managed profile there is nothing
 * to look up (and the owner-user accessor asserts in debug builds), so the lookup is not called.
 * Real lookup failures degrade to no row.
 */
internal fun settingsLeftoverProfileIds(
    isParentProfile: Boolean,
    lookup: () -> List<Int>,
    onFailure: (Throwable) -> Unit = {},
): List<Int> {
    if (!isParentProfile) return emptyList()
    return runCatching(lookup).onFailure(onFailure).getOrDefault(emptyList())
}

// ---------------------------------------------------------------------------
// ViewModel backing the Settings screen.
// ---------------------------------------------------------------------------

private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
private const val SHIZUKU_PERMISSION_REQUEST = 1601
private const val REPAIR_CONVERGENCE_WAIT_MS = 15_000L
private const val REPAIR_CONVERGENCE_POLL_MS = 500L
private const val PRISM_PROBE_PACKAGE = "com.yzddmr6.prismprobe"
private const val PRISM_PROBE_NAME = "PrismProbe"
private const val SHIZUKU_NAME = "Shizuku"
private const val SUSPEND_OPERATION = "space.set_all_frozen"
private const val REPAIR_OPERATION = "space.repair"
private const val DELETE_OPERATION = "space.delete"

/** Centralized PrismSpace repository URL. */
const val PRISM_RELEASES_URL = "https://github.com/yzddmr6/PrismSpace"

class SettingsViewModel(app: Application) : AndroidViewModel(app) {

    private val spaceRepo: SpaceRepository by lazy { SpaceRepositoryProvider.get(getApplication()) }
    private val bridgeHealthRepo: BridgeHealthRepository by lazy { BridgeHealthRepository(getApplication()) }
    private val stateRepo: SpaceStateRepository by lazy { SpaceStateRepository(getApplication()) }
    private val capRepo: CapabilityRepository by lazy { CapabilityRepositoryProvider.get(getApplication()) }

    private val _uiState = MutableStateFlow<SettingsUiModel?>(null)
    val uiState: StateFlow<SettingsUiModel?> = _uiState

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
        } else {
            // The mode sheet is the user-facing Shizuku setup entry. Merely re-checking
            // permission here leaves the documented authorization flow unreachable.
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
                    val apps = spaceRepo.installedApps(dual)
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
        object AllFail : SuspendResult()
        data class PartialFail(val count: Int) : SuspendResult()
        data class Error(val detail: String) : SuspendResult()
    }

    // ---------------------------------------------------------------------------
    // Create/repair entry point. When the profile is absent, this opens the normal setup
    // wizard. When it exists but is paused/locked, it asks Android to bring that profile back.
    // ---------------------------------------------------------------------------
    fun repairSpace(context: Context, activationOnly: Boolean = false) {
        viewModelScope.launch {
            val appContext = context.applicationContext
            if (!stateRepo.refresh("settings_repair")) {
                reportFailure(Failure(FailureReason.SpaceStateUnknown, REPAIR_OPERATION, "refresh failed"))
                return@launch
            }
            val plan = withContext(Dispatchers.IO) {
                val initial = (stateRepo.state.value as? SpaceSnapshot.Loaded)?.state
                    ?: return@withContext null
                if (initial is SpaceState.HalfProvisioned || initial is SpaceState.BridgeDown) {
                    initial.userId?.let(UserHandles::of)?.let { profile ->
                        runCatching { bridgeHealthRepo.refreshHealth(profile) }
                            .onFailure { DiagnosticLog.w(TAG, "refresh bridge health before repair failed", it) }
                    }
                }
                if (!stateRepo.refresh("settings_repair_health")) return@withContext null
                (stateRepo.state.value as? SpaceSnapshot.Loaded)?.state?.let(::recoveryPlan)
            }
            if (plan == null) {
                reportFailure(Failure(FailureReason.SpaceStateUnknown, REPAIR_OPERATION, "no plan"))
                return@launch
            }
            DiagnosticLog.i(TAG, "settings repair plan=$plan activationOnly=$activationOnly")
            // A home-page resume request must not turn into setup or policy repair if facts
            // changed while navigating. Those operations retain their explicit settings entry.
            if (activationOnly && plan !is SpaceRecoveryPlan.Activate &&
                plan !is SpaceRecoveryPlan.OpenProfileUnlock && plan !is SpaceRecoveryPlan.AlreadyReady) {
                refreshCapabilities()
                return@launch
            }
            when (plan) {
                SpaceRecoveryPlan.StartSetup -> {
                    setFeedback(str(R.string.lz_setvm_opening_setup), isError = false)
                    SetupFlow.open(context)
                }
				is SpaceRecoveryPlan.Activate -> {
					setFeedback(str(R.string.lz_setvm_repairing), isError = false)
					val profile = UserHandles.of(plan.userId)
					val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
						runCatching { Users.requestQuietModeDisabled(context, profile) }
							.onFailure { DiagnosticLog.e(TAG, "profile activation failed", it) }
							.getOrDefault(false)
					} else {
						false
					}
                    if (ok) {
                        setFeedback(str(R.string.lz_setvm_space_resumed), isError = false)
                    } else {
                        reportFailure(Failure(FailureReason.SpaceActivationDeclined, REPAIR_OPERATION, "plan=$plan", plan.userId))
                    }
                    refreshCapabilities()
                }
                is SpaceRecoveryPlan.ActivateThenOpenEntry -> {
                    setFeedback(str(R.string.lz_setvm_repairing), isError = false)
                    val profile = UserHandles.of(plan.userId)
                    val active = Users.isProfileAvailable(context, profile) ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                            runCatching { Users.requestQuietModeDisabled(context, profile) }.getOrDefault(false))
                    when {
                        !active -> reportFailure(Failure(FailureReason.SpaceActivationDeclined, REPAIR_OPERATION, "plan=$plan", plan.userId))
                        ProfileEntryLauncher.isEnabled(context, profile) -> {
                            if (ProfileEntryLauncher.start(context, profile)) setFeedback(str(R.string.lz_setvm_bridge_repair_opened_profile), isError = false)
                            else reportFailure(Failure(FailureReason.SpaceEntryUnreachable, REPAIR_OPERATION, "plan=$plan entry did not start", plan.userId))
                        }
                        else -> {
                            // Entry disabled ⟺ profile-side provisioning never ran, so opening the
                            // entry is guaranteed to fail and the bridge is down by definition.
                            // Drive convergence through the always-on trampoline instead.
                            val triggered = ProfileEntryLauncher.startConvergence(context, profile)
                            DiagnosticLog.i(TAG, "settings repair convergence trigger user=${plan.userId} triggered=$triggered")
                            if (triggered) {
                                // Bounded convergence wait; refreshCapabilities() afterwards
                                // carries the final state either way.
                                val deadline = SystemClock.elapsedRealtime() + REPAIR_CONVERGENCE_WAIT_MS
                                while (SystemClock.elapsedRealtime() < deadline) {
                                    val healthy = runCatching {
                                        stateRepo.refresh("settings_repair_convergence") &&
                                            stateRepo.currentState() is SpaceState.Healthy
                                    }.getOrDefault(false)
                                    if (healthy) break
                                    delay(REPAIR_CONVERGENCE_POLL_MS)
                                }
                                setFeedback(str(R.string.lz_setvm_incomplete_repaired), isError = false)
                            } else {
                                reportFailure(Failure(FailureReason.SpaceIncomplete, REPAIR_OPERATION, "plan=$plan convergence not triggered", plan.userId))
                            }
                        }
                    }
                    refreshCapabilities()
                }
                is SpaceRecoveryPlan.OpenProfileUnlock -> {
                    val profile = UserHandles.of(plan.userId)
                    if (ProfileEntryLauncher.start(context, profile)) setFeedback(str(R.string.lz_setvm_unlock_opened_profile), isError = false)
                    else reportFailure(Failure(FailureReason.SpaceEntryUnreachable, REPAIR_OPERATION, "plan=$plan entry did not start", plan.userId))
                    refreshCapabilities()
                }
                is SpaceRecoveryPlan.RepairIncrementally -> {
                    setFeedback(str(R.string.lz_setvm_repairing), isError = false)
                    val result = withContext(Dispatchers.IO) {
                        ProfileRecoveryService.repair(appContext, UserHandles.of(plan.userId))
                    }
                    when {
                        result is ShuttleOutcome.Value && result.value == true ->
                            setFeedback(str(R.string.lz_setvm_incomplete_repaired), isError = false)
                        // The space could not be reached to repair it: the bridge's own reason.
                        result is ShuttleOutcome.Failed -> reportFailure(result.failure)
                        else -> reportFailure(Failure(FailureReason.SpaceIncomplete, REPAIR_OPERATION, "plan=$plan repair declined", plan.userId))
                    }
                    refreshCapabilities()
                }
                is SpaceRecoveryPlan.ReconnectBridge -> {
                    setFeedback(str(R.string.lz_setvm_bridge_repairing), isError = false)
                    val opened = ProfileEntryLauncher.start(context, UserHandles.of(plan.userId))
                    if (opened) {
                        setFeedback(str(R.string.lz_setvm_bridge_repair_opened_profile), isError = false)
                    } else {
                        reportFailure(Failure(FailureReason.SpaceEntryUnreachable, REPAIR_OPERATION, "plan=$plan entry did not start", plan.userId))
                    }
                    refreshCapabilities()
                }
                is SpaceRecoveryPlan.OpenSystemProfileSettings -> {
                    val manager = stateRepo.profileOwnerPackage(plan.userId) ?: "unknown"
                    reportFailure(Failure(FailureReason.WorkProfileSlotOccupied, REPAIR_OPERATION, "owner=$manager", plan.userId))
                    (context as? Activity)?.let(PrismSetup::promptManualRemoval)
                }
                is SpaceRecoveryPlan.WaitForProvisioning ->
                    setFeedback(str(R.string.lz_setvm_provisioning_active), isError = false)
                is SpaceRecoveryPlan.AlreadyReady -> {
                    setFeedback(str(R.string.lz_setvm_space_already_ready), isError = false)
                    refreshCapabilities()
                }
            }
        }
    }

    // Delete is exposed from Settings, but still delegates to the existing space deletion path.
    fun deleteDualSpace(activity: Activity?) {
        if (activity == null) {
            reportFailure(Failure(FailureReason.Unexpected, DELETE_OPERATION, "no host activity"))
            return
        }
        val res: StringResolver = prismResolver(getApplication())
        viewModelScope.launch {
            setFeedback(res(R.string.lz_vm_deleting_space, emptyArray()), isError = false)
            if (!stateRepo.refresh("settings_delete_preflight")) {
                reportFailure(Failure(FailureReason.SpaceStateUnknown, DELETE_OPERATION, "refresh failed"))
                return@launch
            }
            val space = withContext(Dispatchers.IO) {
                val state = (stateRepo.state.value as? SpaceSnapshot.Loaded)?.state
                    ?: return@withContext null
                state.userId?.let { userId ->
                    spaceRepo.dualSpace() ?: PrismSpace(
                        id = DUAL_SPACE_ID,
                        userId = userId,
                        kind = PrismSpaceKind.Dual,
                        displayName = res(R.string.lz_vm_default_space_name, emptyArray()),
                    )
                }
            }
            if (space == null) {
                reportFailure(Failure(FailureReason.SpaceMissing, DELETE_OPERATION, "no space to delete"))
                refreshCapabilities()
                return@launch
            }
            val result = SpaceDeletionCoordinator.delete(
                getApplication(),
                space,
            )
            when (result) {
                DeleteSpaceResult.Success -> {
                    // Pending-install markers target a space that no longer exists — clear them so the
                    // home todo card and the main-space rows stop offering 待安装 for a deleted space.
                    ClonePreparationStore.clear(getApplication())
                    setFeedback(res(R.string.lz_vm_delete_success, emptyArray()), isError = false)
                }
                is DeleteSpaceResult.Failed -> {
                    reportFailure(result.failure)
                    if (result.routeToSystemRemoval) PrismSetup.promptManualRemoval(activity)
                }
            }
            refreshCapabilities()
        }
    }

    /** Leftover spaces are never removed in-app: only the existing system removal guidance. */
    fun openLeftoverSpaceRemoval(activity: Activity?) {
        val ids = _uiState.value?.leftoverProfileIds.orEmpty()
        DiagnosticLog.i(TAG, "leftover space removal guidance users=$ids opened=${activity != null}")
        activity ?: return
        PrismSetup.promptManualRemoval(activity, R.string.lz_set_leftover_spaces_removal_message)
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
            leftoverProfileIds = settingsLeftoverProfileIds(
                isParentProfile = Users.isParentProfile(),
                lookup = { Users.getLeftoverProfiles().map { it.toId() } },
                onFailure = { DiagnosticLog.w(TAG, "leftover space lookup failed", it) },
            ),
        )
        val freezeState = observeSpaceFreezeState(context, presentation.kind)
        val spaceAction = settingsSpaceAction(
            presentation.kind,
            presentation.bridgeCause,
            prismResolver(context),
            isMiui = com.yzddmr6.prismspace.util.RomVariants.isMiui(),
        )
        val dual = spaceRepo.dualSpace()
        val usability = dual?.let { spaceRepo.usabilityOf(it) } ?: SpaceUsability.NotProvisioned
        val cloneCount = runCatching {
            val self = context.packageName
            // Same counting rule as Home: user apps and system apps enabled by choice.
            spaceRepo.dualSpace()?.let { d ->
                spaceRepo.installedApps(d).count { app ->
                    app.shouldShowAsEnabled() && app.countsAsUserClone(self)
                }
            } ?: 0
        }.getOrElse { 0 }
        return result.copy(
            feedbackMessage = current?.feedbackMessage,
            feedbackIsError = current?.feedbackIsError ?: false,
            spaceFreezeState = freezeState,
            spaceUsability = usability,
            cloneCount = cloneCount,
            spaceActionTitle = spaceAction.title,
            spaceActionSummary = spaceAction.summary,
            spaceActionNeedsConfirmation = spaceAction.needsConfirmation,
            spaceActionEnabled = spaceAction.enabled,
        )
    }

    private fun observeSpaceFreezeState(context: Context, kind: SpacePresentationKind): SpaceFreezeState {
        if (kind != SpacePresentationKind.Ready) return SpaceFreezeState.Unknown
        return runCatching {
            val dual = spaceRepo.dualSpace() ?: return@runCatching SpaceFreezeState.Unknown
            val self = context.packageName
            val facts = spaceRepo.installedApps(dual)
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
            spaceActionTitle = str(R.string.lz_set_state_unavailable_title),
            spaceActionSummary = str(R.string.lz_set_state_unavailable_summary),
            spaceActionNeedsConfirmation = false,
            spaceActionEnabled = false,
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
                normalMode = SettingsModeRow("", "", "", false),
                shizukuAdbMode = SettingsModeRow("", "", "", false),
                rootMode = SettingsModeRow("", "", "", false),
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
