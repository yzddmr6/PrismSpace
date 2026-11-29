package com.yzddmr6.prismspace.prism.compose.space

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.failure.LadderOutcome
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.nav.AppLaunchSignals
import com.yzddmr6.prismspace.prism.compose.vm.ActionFeedback
import com.yzddmr6.prismspace.prism.compose.vm.AppFeedbackBus
import com.yzddmr6.prismspace.prism.compose.vm.slotHolderLabel
import com.yzddmr6.prismspace.prism.failure.FailureCenter
import com.yzddmr6.prismspace.prism.service.ProfileEntryLauncher
import com.yzddmr6.prismspace.prism.service.ProfileRecoveryService
import com.yzddmr6.prismspace.setup.SetupFlow
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.space.SpaceState
import com.yzddmr6.prismspace.util.PrismLocale
import com.yzddmr6.prismspace.util.UserHandles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.yzddmr6.prismspace.MainActivity
import com.yzddmr6.prismspace.prism.compose.nav.OneShotSignal
import com.yzddmr6.prismspace.prism.compose.nav.startShell
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A request to start the deletion flow (plan first) on the Settings space section. */
data class DeletionRequest(val userId: Int?, val recreateAfter: Boolean)

object SpaceLifecycleSignals {
    private val deletion = OneShotSignal<DeletionRequest>()
    val deletionRequests: Flow<DeletionRequest> = deletion.requests

    /**
     * [userId] null = the primary dual space. The Settings tab is opened by the caller. Only the shell
     * itself may ask ([deletionHandoff]): a deletion request never waits for a later, unrelated start.
     */
    fun requestDeletion(userId: Int?, recreateAfter: Boolean): Boolean = deletion.emit(DeletionRequest(userId, recreateAfter))
}

/** How a destructive space request issued from some screen reaches the user. */
enum class DeletionHandoff {
    /** Issued by the shell: the Settings space section plans it and asks for confirmation there. */
    PlanInShell,
    /** Issued elsewhere (share sheet, launcher shortcut): the shell is brought to its Settings space
     *  section, where the user starts the deletion; nothing is confirmed on its own. */
    OpenSettingsOnly,
}

internal fun deletionHandoff(issuedByShell: Boolean): DeletionHandoff =
    if (issuedByShell) DeletionHandoff.PlanInShell else DeletionHandoff.OpenSettingsOnly

/** Whether [context] is (or wraps) the main shell activity. */
internal fun isShellContext(context: Context): Boolean {
    var current: Context? = context
    while (current is android.content.ContextWrapper) {
        if (current is MainActivity) return true
        current = current.baseContext
    }
    return false
}

/**
 * Runs the primary action for the Home main button, the Settings space row and the failure card's
 * next step: one process-wide executor, so its progress is the same on every screen and a second
 * tap while it runs does nothing. Success is reported only for a re-classified healthy space.
 */
object SpaceActionRunner {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _running = MutableStateFlow<SpaceAction?>(null)
    val running: StateFlow<SpaceAction?> = _running

    /** [requested] is the action the user saw; null runs whatever the fresh state asks for. */
    fun run(context: Context, requested: SpaceAction?) {
        if (_running.value != null) return
        _running.value = requested ?: SpaceAction.Retry
        val repository = SpaceStateRepository(context)
        scope.launch {
            try {
                val outcome = runSpaceAction(requested, steps(context, repository))
                report(context, outcome)
            } finally {
                _running.value = null
            }
        }
    }

    private fun steps(context: Context, repository: SpaceStateRepository) = SpaceActionSteps(
        classify = { reason ->
            // Re-verify the connection every time instead of waiting out the health cache.
            repository.currentState()?.userId?.let { SpaceBridgeHealthStores.app.invalidate(it) }
            repository.refreshAndRead(reason)
        },
        perform = { action, state -> perform(context, action, state) },
        log = { DiagnosticLog.i(TAG, it) },
        primary = { currentSpaceCatalog(context).firstOrNull { it.category == SpaceCategory.Mine } },
    )

    private suspend fun perform(context: Context, action: SpaceAction, state: SpaceState): ActionStep {
        val userId = state.userId
        fun failed(reason: FailureReason, detail: String) = ActionStep.Failed(Failure(reason, SPACE_ACTION_OPERATION, "action=$action $detail", userId))
        return when (action) {
            SpaceAction.Create -> { SetupFlow.open(context); ActionStep.HandedOff }
            SpaceAction.DeleteAndRecreate -> {
                when (deletionHandoff(isShellContext(context))) {
                    DeletionHandoff.PlanInShell -> {
                        SpaceLifecycleSignals.requestDeletion(userId, recreateAfter = true)
                        AppLaunchSignals.signalOpenRunMode()   // the Settings tab, whose space section runs the plan
                    }
                    DeletionHandoff.OpenSettingsOnly -> {
                        DiagnosticLog.i(TAG, "delete_and_recreate handoff=open_settings_only")
                        if (!startShell(context, openSettings = true))
                            return failed(FailureReason.Unexpected, "shell not started for delete and recreate")
                    }
                }
                ActionStep.HandedOff
            }
            // Not deletable by PrismSpace: say who holds the slot; its next step is system settings.
            SpaceAction.SlotHeldByOther -> failed(FailureReason.WorkProfileSlotOccupied, "owner is another app")
            SpaceAction.Resume -> {
                val profile = UserHandles.of(userId ?: return failed(FailureReason.SpaceMissing, "no user"))
                // Judged after the user is back from the system confirmation, never by a timer running inside it.
                when (activateProfile(context, profile)) {
                    // Not resumed yet is not "not resumed": the executor's wait keeps reading the facts.
                    ActivationVerdict.Resumed, ActivationVerdict.Pending -> ActionStep.Started
                    ActivationVerdict.RequestFailed -> failed(FailureReason.SpaceActivationDeclined, "activation request not delivered")
                    ActivationVerdict.NotShown -> failed(FailureReason.SpaceActivationDeclined, "no system confirmation took the focus, profile unchanged")
                    ActivationVerdict.NotResumed -> failed(FailureReason.SpaceActivationDeclined, "user back, profile still paused")
                }
            }
            SpaceAction.Unlock -> {
                val profile = UserHandles.of(userId ?: return failed(FailureReason.SpaceMissing, "no user"))
                // Android shows the work-profile credential prompt; the user continues there.
                if (ProfileEntryLauncher.start(context, profile)) ActionStep.HandedOff
                else failed(FailureReason.SpaceEntryUnreachable, "entry did not start")
            }
            SpaceAction.Reconnect -> {
                val profile = UserHandles.of(userId ?: return failed(FailureReason.SpaceMissing, "no user"))
                // No page first; the entry page only when the no-UI step could not connect (design D1).
                // Either way the executor's wait reads the healthy classification back.
                when (val connected = connectSpace(context, profile, allowPage = true)) {
                    is LadderOutcome.Value -> ActionStep.Started
                    is LadderOutcome.Failed -> ActionStep.Failed(connected.failure)
                }
            }
            SpaceAction.ContinueSetup -> continueSetup(context, state as? SpaceState.HalfProvisioned ?: return failed(FailureReason.SpaceIncomplete, "state=$state"))
            SpaceAction.Retry, SpaceAction.None -> ActionStep.HandedOff
        }
    }

    /** Resumable: the profile-side incremental provisioning over the bridge. Otherwise: make the
     *  profile available, then open its entry, or drive convergence through the trampoline when the
     *  entry was never enabled. */
    private suspend fun continueSetup(context: Context, state: SpaceState.HalfProvisioned): ActionStep {
        val profile = UserHandles.of(state.userId)
        fun failed(reason: FailureReason, detail: String) =
            ActionStep.Failed(Failure(reason, SPACE_ACTION_OPERATION, "action=ContinueSetup $detail", state.userId))
        if (state.resumable) {
            return when (val result = withContext(Dispatchers.IO) { ProfileRecoveryService.repair(context, profile) }) {
                is ShuttleOutcome.Value -> if (result.value == true) ActionStep.Started else failed(FailureReason.SpaceIncomplete, "repair declined")
                is ShuttleOutcome.Failed -> ActionStep.Failed(result.failure)
            }
        }
        when (val verdict = activateProfile(context, profile)) {
            ActivationVerdict.Resumed -> Unit
            // Still coming up: what follows needs it running, so the executor's wait reads the facts.
            ActivationVerdict.Pending -> return ActionStep.Started
            else -> return failed(FailureReason.SpaceActivationDeclined, "profile not available verdict=$verdict")
        }
        return if (ProfileEntryLauncher.isEnabled(context, profile)) {
            if (ProfileEntryLauncher.start(context, profile)) ActionStep.Started else failed(FailureReason.SpaceEntryUnreachable, "entry did not start")
        } else {
            if (ProfileEntryLauncher.startConvergence(context, profile)) ActionStep.Started else failed(FailureReason.SpaceIncomplete, "convergence not triggered")
        }
    }

    private fun report(context: Context, outcome: SpaceActionOutcome) {
        when (outcome) {
            is SpaceActionOutcome.Healthy -> AppFeedbackBus.emit(
                ActionFeedback(PrismLocale.wrap(context).getString(R.string.lz_space_action_healthy), isError = false),
            )
            is SpaceActionOutcome.Failed -> FailureCenter.report(
                context,
                outcome.failure,
                subject = if (outcome.failure.reason == FailureReason.WorkProfileSlotOccupied)
                    currentSpaceCatalog(context).firstOrNull { it.category == SpaceCategory.Mine }?.let { slotHolderLabel(context, it) } else null,
                action = nextStepAfter(outcome),
            )
            // Still on its way: said as progress, never as a failure card; the state flow shows the rest.
            is SpaceActionOutcome.Pending -> AppFeedbackBus.emit(
                ActionFeedback(PrismLocale.wrap(context).getString(R.string.lz_space_action_pending), isError = false),
            )
            is SpaceActionOutcome.HandedOff, is SpaceActionOutcome.NothingToDo, is SpaceActionOutcome.Superseded -> Unit
        }
    }

    private const val TAG = "Prism.SpaceAction"
}

/**
 * The failure's next step, when it is not the reason's default: continuing an incomplete space
 * whose owner is not known to be PrismSpace points to the deletion ladder (design D1). Only an
 * answered refusal (repair declined, convergence not triggered) gets here: a space that is merely
 * not healthy yet is [SpaceActionOutcome.Pending], whose presentation offers nothing destructive.
 */
internal fun nextStepAfter(outcome: SpaceActionOutcome.Failed): FailureAction? {
    val state = outcome.state
    return if (outcome.action == SpaceAction.ContinueSetup && outcome.failure.reason == FailureReason.SpaceIncomplete &&
        state is SpaceState.HalfProvisioned && state.prismIsOwner != true) FailureAction.DeleteSpace else null
}

/**
 * The system screen where a work profile is removed: the managed-profile settings page, then
 * account sync settings, then Settings itself — each used only when it resolves on this ROM.
 * `android.settings.MANAGED_PROFILE_SETTINGS` is not part of the public SDK constants, hence the literal.
 */
fun systemProfileSettingsIntent(context: Context): Intent? {
    val candidates = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) add(MANAGED_PROFILE_SETTINGS)
        add(Settings.ACTION_SYNC_SETTINGS)
        add(Settings.ACTION_SETTINGS)
    }
    val pm = context.packageManager
    return candidates.asSequence()
        .map { Intent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        .firstOrNull { it.resolveActivity(pm) != null }
}

private const val MANAGED_PROFILE_SETTINGS = "android.settings.MANAGED_PROFILE_SETTINGS"
