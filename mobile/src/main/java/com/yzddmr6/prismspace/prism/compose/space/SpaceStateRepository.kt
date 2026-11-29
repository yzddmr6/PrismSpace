package com.yzddmr6.prismspace.prism.compose.space

import android.content.Context
import android.os.UserHandle
import android.os.UserManager
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.bridge.Bridge
import com.yzddmr6.prismspace.bridge.BridgeTargets
import com.yzddmr6.prismspace.bridge.ProfileProvisioningFactsDto
import com.yzddmr6.prismspace.bridge.QueryProfileProvisioningFacts
import com.yzddmr6.prismspace.shuttle.ShuttleNotReadyCause
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.shuttle.SPACE_UNAVAILABLE
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.space.ProfileOwnershipEvidenceCollector
import com.yzddmr6.prismspace.space.SpaceBridgeCause
import com.yzddmr6.prismspace.space.SpaceFacts
import com.yzddmr6.prismspace.space.SpaceInvalidationEvents
import com.yzddmr6.prismspace.space.SpaceProfileFacts
import com.yzddmr6.prismspace.space.SpaceState
import com.yzddmr6.prismspace.space.SpaceStateClassifier
import com.yzddmr6.prismspace.util.DevicePolicies
import com.yzddmr6.prismspace.util.Modules
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.Users.Companion.toId
import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface SpaceSnapshot {
    object Loading : SpaceSnapshot
    data class Loaded(val state: SpaceState) : SpaceSnapshot
    data class Failed(val failure: SpaceSnapshotFailure, val lastKnown: SpaceState?) : SpaceSnapshot
}

data class SpaceSnapshotFailure(val type: String, val detail: String?) {
    companion object {
        fun from(error: Throwable) = SpaceSnapshotFailure(
            type = error.javaClass.simpleName.ifBlank { error.javaClass.name },
            detail = error.message?.replace(Regex("\\s+"), " ")?.trim()?.take(160),
        )
    }
}

/** Process-wide observable space state. Reading [state] never performs IO. */
class SpaceStateRepository(context: Context) {
    private val appContext = context.applicationContext
    private val store = SpaceStateStores.app(appContext)
    private val facts = SpaceStateFactCollector(appContext)

    val state: StateFlow<SpaceSnapshot> get() = store.state

    suspend fun refresh(reason: String): Boolean = store.refresh(reason)

    /** A creation attempt is authorized only by its own successful fact collection. */
    suspend fun preflightCreate(): SpaceState? = store.refreshAndRead("preflight_create")

    /** A destructive route is authorized only by facts collected for that exact attempt. */
    suspend fun preflightDelete(): SpaceState? = store.refreshAndRead("preflight_delete")

    /** Most recent facts line behind the current classification; diagnostics-export only. */
    fun lastFactsDiagnosticLine(): String? = store.lastFactsLine

    /** The facts behind the current classification (every visible profile), for the space catalogue. */
    fun lastFacts(): SpaceFacts? = store.lastFacts

    /** A fresh classification for an action decision; null when collection failed. */
    suspend fun refreshAndRead(reason: String): SpaceState? = store.refreshAndRead(reason)

    /** Re-classify soon, e.g. after a new inventory added owner facts. */
    fun invalidate(reason: String) = store.invalidate(reason)

    /**
     * A screen came to the front or the user asked to refresh: one invalidation request to the single
     * source. Screens never read the state themselves; they render what the source publishes.
     */
    fun requestFromScreen(screen: String) = store.invalidate("${SpaceInvalidationEvents.InternalEvent.ScreenRequest}:$screen")

    /** Java bridge for legacy callers. Invoke from a worker thread only. */
    fun preflightCreateBlocking(): SpaceState? = runBlocking { preflightCreate() }

    /** Initial Activity routing may wait off-main, but must not guess if collection keeps failing. */
    fun awaitInitialStateBlocking(timeoutMs: Long): SpaceState? = runBlocking {
        withTimeoutOrNull(timeoutMs) { store.refreshAndRead("initial_route") }
    }

    /** Fresh facts for a gate decision; null when collection failed or timed out. Worker thread only. */
    fun refreshBlocking(reason: String, timeoutMs: Long): SpaceState? = runBlocking {
        withTimeoutOrNull(timeoutMs) { store.refreshAndRead(reason) }
    }

    /** Non-blocking adapter for legacy repository APIs. */
    fun currentState(): SpaceState? = (state.value as? SpaceSnapshot.Loaded)?.state

    fun userHandle(userId: Int): UserHandle? = facts.userHandle(userId)

    fun profileOwnerPackage(userId: Int): String? = facts.profileOwnerPackage(userId)

    internal companion object {
        @JvmStatic fun shouldOpenSetup(state: SpaceState?): Boolean = state == SpaceState.NoProfile
        const val TAG = "Prism.SpaceState"
    }
}

internal class SpaceStateStore(
    private val collector: suspend (String) -> SpaceState,
    private val scope: CoroutineScope,
    private val debounceMs: Long = 300L,
    private val retryMs: Long = 1_000L,
    private val onCollectionFailure: (String, Throwable) -> Unit = { _, _ -> },
) {
    private val mutableState = MutableStateFlow<SpaceSnapshot>(SpaceSnapshot.Loading)
    private val refreshMutex = Mutex()
    private var inFlight: Deferred<Boolean>? = null
    private val invalidations = Channel<String>(Channel.CONFLATED)

    val state: StateFlow<SpaceSnapshot> = mutableState.asStateFlow()
    @Volatile var lastFactsLine: String? = null; internal set
    @Volatile var lastFacts: SpaceFacts? = null; internal set

    init {
        scope.launch {
            mutableState.subscriptionCount
                .map { it > 0 }
                .distinctUntilChanged()
                .collect { active ->
                    if (active) invalidations.trySend(
                        if (mutableState.value == SpaceSnapshot.Loading) "initial" else "subscriber_resumed",
                    )
                }
        }
        scope.launch {
            for (firstReason in invalidations) {
                if (mutableState.subscriptionCount.value == 0) continue
                var reason = firstReason
                if (reason != "initial") {
                    delay(debounceMs)
                    while (true) {
                        reason = invalidations.tryReceive().getOrNull() ?: break
                    }
                }
                while (mutableState.subscriptionCount.value > 0 && !refreshOnce(reason)) {
                    delay(retryMs)
                    reason = "retry:$reason"
                }
            }
        }
    }

    suspend fun refresh(reason: String): Boolean = refreshOnce(reason)

    suspend fun refreshAndRead(reason: String): SpaceState? {
        if (!refreshOnce(reason)) return null
        return (mutableState.value as? SpaceSnapshot.Loaded)?.state
    }

    private suspend fun refreshOnce(reason: String): Boolean {
        val work = refreshMutex.withLock {
            inFlight?.takeIf { it.isActive } ?: scope.async {
                try {
                    mutableState.value = SpaceSnapshot.Loaded(collector(reason))
                    true
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    runCatching { onCollectionFailure(reason, error) }
                    val lastKnown = when (val previous = mutableState.value) {
                        is SpaceSnapshot.Loaded -> previous.state
                        is SpaceSnapshot.Failed -> previous.lastKnown
                        SpaceSnapshot.Loading -> null
                    }
                    mutableState.value = SpaceSnapshot.Failed(SpaceSnapshotFailure.from(error), lastKnown)
                    false
                }
            }.also { inFlight = it }
        }
        return try {
            work.await()
        } finally {
            refreshMutex.withLock {
                if (inFlight === work) inFlight = null
            }
        }
    }

    fun invalidate(reason: String) {
        invalidations.trySend(reason)
    }
}

private object SpaceStateStores {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var appStore: SpaceStateStore? = null

    fun app(context: Context): SpaceStateStore = appStore ?: synchronized(this) {
        appStore ?: create(context.applicationContext).also { appStore = it }
    }

    private fun create(context: Context): SpaceStateStore {
        lateinit var store: SpaceStateStore
        val scopedCleanup = SpaceScopedCleanupTracker()
        store = SpaceStateStore(
            collector = { reason ->
                withContext(Dispatchers.IO) {
                    val facts = SpaceStateFactCollector(context).facts()
                    val classified = SpaceStateClassifier.classify(facts, Modules.MODULE_ENGINE)
                    store.lastFacts = facts
                    // Caches that live and die with a space are settled before the state is published,
                    // from this and the previous successful classification only: undetermined concludes nothing.
                    applySpaceScopedCleanup(context, scopedCleanup.onCollected(facts, classified))
                    // A deciding fact is unknown: the store's unreadable branch (Failed + last known
                    // state, primary action retry), never a guessed state.
                    classified ?: throw SpaceStateUndetermined(facts.diagnosticLine())
                    classified.also { state ->
                        val line = "reason=$reason ${facts.diagnosticLine()} -> $state"
                        store.lastFactsLine = line
                        store.lastFacts = facts
                        // A state snapshot: written only when the facts or the verdict changed.
                        DiagnosticLog.onChange(SpaceStateRepository.TAG, "space_facts", "${facts.diagnosticLine()} -> $state")
                        SpaceBridgeAutoRecovery.maybeRecover(context, state) { userId ->
                            // The carrier exchange completes in ~1s; nudge a re-verification so the
                            // UI flips back to Healthy promptly instead of waiting out the health TTL.
                            scope.launch {
                                delay(2_500L)
                                SpaceBridgeHealthStores.app.invalidate(userId)
                                store.invalidate("${SpaceInvalidationEvents.InternalEvent.AutoRecoverRecheck}:user=$userId")
                            }
                        }
                    }
                }
            },
            scope = scope,
            onCollectionFailure = { reason, error ->
                // An undetermined state is retried while observed: logged once per distinct facts line.
                if (error is SpaceStateUndetermined) DiagnosticLog.onChange(SpaceStateRepository.TAG, "space_facts", "${error.message} -> undetermined")
                else DiagnosticLog.e(SpaceStateRepository.TAG, "state collection failed reason=$reason", error)
            },
        )
        // The one consumer of SpaceInvalidationEvents. Broadcasts arrive through Users' single receiver;
        // ACTION_PROFILE_OWNER_CHANGED is delivered only inside the managed profile, never here.
        Users.addChangeListener { action ->
            if (action == android.content.Intent.ACTION_MANAGED_PROFILE_ADDED)
                SpaceProvisioningTracker.finished(ProvisioningEndSignal.ProfileAdded)
            store.invalidate("users:$action")
        }
        registerProfilePackageInvalidation(context) { event, userId -> store.invalidate("packages:$event:user=$userId") }
        SpaceBridgeHealthStores.app.addAvailabilityListener { profileId, available ->
            store.invalidate("${SpaceInvalidationEvents.InternalEvent.BridgeAvailabilityChanged}:user=$profileId,available=$available")
        }
        SpaceProvisioningTracker.addListener { reason -> store.invalidate(reason) }
        scope.launch {
            SpaceInventoryStore.inventory.drop(1).collect { store.invalidate(SpaceInvalidationEvents.InternalEvent.InventoryPublished.name) }
        }
        return store
    }
}

/** Collects Android facts; all policy remains in the shared pure classifier. */
private class SpaceStateFactCollector(private val appContext: Context) {
    private val bridgeHealth = BridgeHealthRepository(appContext)
    private val ownershipEvidence = ProfileOwnershipEvidenceCollector(appContext, SpaceStateRepository.TAG)

    fun facts(): SpaceFacts {
        runCatching { Users.refreshUsers(appContext) }
            .onFailure { DiagnosticLog.w(SpaceStateRepository.TAG, "refresh users before classification failed", it) }
        // An unreadable profile list is a failed collection (the store keeps the last known state and
        // retries), never "no profiles" — that would read as "not created" and open setup.
        val userManager = checkNotNull(appContext.getSystemService(UserManager::class.java)) { "UserManager unavailable" }
        val profiles = userManager.userProfiles.orEmpty()
            .filterNot { it == Users.current() }
        return SpaceFacts(profiles.map { profile ->
            collectProfileFacts(userManager, profile)
        })
    }

    fun userHandle(userId: Int): UserHandle? =
        appContext.getSystemService(UserManager::class.java)?.userProfiles
            ?.firstOrNull { it.toId() == userId }

    fun profileOwnerPackage(userId: Int): String? = userHandle(userId)?.let { profile ->
        DevicePolicies.getProfileOwnerAsUser(appContext, profile)?.orElse(null)?.packageName
    }

    private fun collectProfileFacts(
        userManager: UserManager,
        profile: UserHandle,
    ): SpaceProfileFacts {
        val userId = profile.toId()
        val evidence = ownershipEvidence.collect(profile)
        val packagePresent = evidence.prismPackagePresent
        val markerPresent = evidence.ownershipMarkerPresent
        // Unreadable runtime facts stay unknown; the classifier never turns them into "paused" or "locked".
        val running = Users.profileRunningFact(appContext, profile)
        val quiet = Users.profileQuietModeFact(appContext, profile)
        val unlocked = Users.profileUnlockedFact(appContext, profile)
        // Only a profile with definite PrismSpace evidence receives bridge traffic (never foreign or undetermined).
        val ours = SpaceStateClassifier.hasPrismOwnershipEvidence(evidence.toFacts(userId), Modules.MODULE_ENGINE) &&
            !SpaceStateClassifier.isForeign(evidence.toFacts(userId), Modules.MODULE_ENGINE)
        val foreign = !ours
        val cachedHealth = if (foreign) null else bridgeHealth.cachedHealth(profile) ?: if (
            shouldProbeBridgeHealth(foreign, packagePresent, running, unlocked, quiet)
        ) {
            runCatching { bridgeHealth.refreshHealth(profile) }
                .onFailure {
                    DiagnosticLog.w(SpaceStateRepository.TAG, "bridge health unavailable user=$userId", it)
                }
                .getOrNull()
        } else null
        // The one probe → state mapping: no health (the probe was not made, failed, or got no answer
        // before this profile ever answered) is "not known yet" (null, NotChecked), never "down".
        val probedReady = cachedHealth?.available
        // The profile's own answer is the only source of "provisioning complete" (the marker is not):
        // asked whenever the bridge to a profile carrying our package is up, marked or not.
        val exact = if (!foreign && packagePresent == true && probedReady == true) exactProfileFacts(profile) else null
        // No answer to that question is the bridge not having answered yet ("checking"), not an
        // unreadable fact: the state stays BridgeDown(NotChecked) until the profile answers.
        val unanswered = probedReady == true && exact == null
        val bridgeReady = if (unanswered) null else probedReady
        if (exact?.profileOwner == true && exact.provisionComplete == true) {
            SpaceProvisioningTracker.finished(ProvisioningEndSignal.ProvisioningProbe)
        }

        return SpaceProfileFacts(
            userId = userId,
            prismPackagePresent = packagePresent,
            ownershipMarkerPresent = markerPresent,
            provisioningActive = SpaceProvisioningTracker.isActive(),
            running = running,
            unlocked = unlocked,
            quietMode = quiet,
            bridgeReady = bridgeReady,
            bridgeCause = if (unanswered) SpaceBridgeCause.NotChecked else cachedHealth?.ping?.toBridgeCause() ?: SpaceBridgeCause.NotChecked,
            // Without the profile's own answer, the latest user-triggered inventory may know the owner.
            profileOwner = exact?.profileOwner ?: inventoryOwnerFact(userId),
            provisionComplete = exact?.provisionComplete,
            profileOwnerPackage = evidence.profileOwnerPackage,
            vendorProfileType = evidence.vendorProfileType,
        )
    }

    private fun inventoryOwnerFact(userId: Int): Boolean? = when (val owner = SpaceInventoryStore.ownerOf(userId)) {
        OwnerFact.Unknown -> null
        OwnerFact.None -> false
        is OwnerFact.Package -> owner.packageName == Modules.MODULE_ENGINE
    }

    private fun exactProfileFacts(profile: UserHandle): ProfileProvisioningFactsDto? {
        val target = BridgeTargets.profile(profile.toId()) ?: return null
        return when (val result = Bridge.inProfile(appContext, target)
            .execute(QueryProfileProvisioningFacts, timeoutMs = 1_500L)) {
            is ShuttleOutcome.Value -> result.value
            else -> null
        }
    }

    private fun ShuttleOutcome<Boolean>.toBridgeCause(): SpaceBridgeCause = when (this) {
        is ShuttleOutcome.Value -> SpaceBridgeCause.NotChecked
        is ShuttleOutcome.Failed -> when {
            notReady == ShuttleNotReadyCause.PermissionDenied -> SpaceBridgeCause.PermissionDenied
            notReady == ShuttleNotReadyCause.UnknownAuthority -> SpaceBridgeCause.ProviderUnavailable
            notReady == ShuttleNotReadyCause.PermissionPresentCallFailed -> SpaceBridgeCause.Failed
            failure.reason == FailureReason.SpaceNotResponding -> SpaceBridgeCause.TimedOut
            failure.reason in SPACE_UNAVAILABLE -> SpaceBridgeCause.ProfileUnavailable
            else -> SpaceBridgeCause.Failed
        }
    }
}

/** Bridge health is probed only for a non-foreign profile that definitely carries our package and
 *  can serve the provider (definitely running, unlocked, not quiet); an unknown fact skips the probe. */
internal fun shouldProbeBridgeHealth(
    foreign: Boolean,
    packagePresent: Boolean?,
    running: Boolean?,
    unlocked: Boolean?,
    quiet: Boolean?,
): Boolean = !foreign && packagePresent == true && running == true && unlocked == true && quiet == false

private fun SpaceFacts.diagnosticLine(): String = profiles.joinToString(
    prefix = "Prism.SpaceState facts(profiles=[",
    postfix = "])",
) { p ->
    "${p.userId}:pkg=${p.prismPackagePresent},marker=${p.ownershipMarkerPresent}," +
        "owner=${p.profileOwnerPackage ?: "-"},running=${p.running},unlocked=${p.unlocked}," +
        "quiet=${p.quietMode},bridge=${p.bridgeReady},complete=${p.provisionComplete},type=${p.vendorProfileType}"
}

/** A fact the classification depends on could not be read (see [SpaceStateClassifier.classify]). */
internal class SpaceStateUndetermined(factsLine: String) : IllegalStateException(factsLine)

/** The provisioning end signals the main space can observe (ACTION_PROFILE_OWNER_CHANGED is not one: it is
 *  delivered only to the managed profile, see [SpaceInvalidationEvents.broadcasts]). */
internal enum class ProvisioningEndSignal {
    ActivityResult,
    ProfileAdded,
    ProvisioningProbe,
}

/**
 * [schedule] runs its action after the delay: the deadline has a timer of its own, so an expired
 * provisioning is re-classified when it expires, not at the next unrelated event.
 */
internal class ProvisioningStateMachine(
    private val nowMs: () -> Long,
    private val timeoutMs: Long,
    private val onTimeout: () -> Unit,
    private val schedule: (delayMs: Long, action: () -> Unit) -> Unit = { _, _ -> },
) {
    private var deadlineMs = 0L

    @Synchronized fun start() {
        deadlineMs = nowMs() + timeoutMs
        schedule(timeoutMs) { isActive() }
    }

    @Synchronized fun finish(@Suppress("UNUSED_PARAMETER") signal: ProvisioningEndSignal): Boolean {
        if (deadlineMs == 0L) return false
        if (expireIfNeeded()) return false
        deadlineMs = 0L
        return true
    }

    @Synchronized fun clear(): Boolean {
        if (deadlineMs == 0L) return false
        if (expireIfNeeded()) return false
        deadlineMs = 0L
        return true
    }

    @Synchronized fun isActive(): Boolean {
        if (deadlineMs == 0L) return false
        if (!expireIfNeeded()) return true
        return false
    }

    private fun expireIfNeeded(): Boolean {
        if (nowMs() < deadlineMs) return false
        deadlineMs = 0L
        onTimeout()
        return true
    }
}

/** Parent-process lifecycle signal for system and root provisioning hand-offs. */
object SpaceProvisioningTracker {
    private const val TIMEOUT_MS = 10 * 60_000L
    private const val TAG = "Prism.SpaceProvisioning"
    private val listeners = CopyOnWriteArraySet<(String) -> Unit>()
    private val timers = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val state = ProvisioningStateMachine(
        nowMs = android.os.SystemClock::elapsedRealtime,
        timeoutMs = TIMEOUT_MS,
        onTimeout = {
            DiagnosticLog.w(TAG, "reason=provisioning_timeout")
            notifyChanged(SpaceInvalidationEvents.InternalEvent.ProvisioningTimedOut.name)
        },
        schedule = { delayMs, action -> timers.launch { delay(delayMs); action() } },
    )

    @JvmStatic fun markStarted() {
        state.start()
        notifyChanged(SpaceInvalidationEvents.InternalEvent.ProvisioningStarted.name)
    }

    @JvmStatic fun markReturnedSuccess() = finished(ProvisioningEndSignal.ActivityResult)

    @JvmStatic fun clear() {
        if (state.clear()) {
            notifyChanged(SpaceInvalidationEvents.InternalEvent.ProvisioningCleared.name)
        }
    }

    internal fun finished(signal: ProvisioningEndSignal) {
        if (state.finish(signal)) {
            notifyChanged("${SpaceInvalidationEvents.InternalEvent.ProvisioningFinished}:${signal.name}")
        }
    }

    fun isActive(): Boolean = state.isActive()

    internal fun addListener(listener: (String) -> Unit) {
        listeners += listener
    }

    private fun notifyChanged(reason: String) {
        listeners.forEach { it(reason) }
    }
}

/**
 * LauncherApps callbacks for packages of a profile other than this user ([SpaceInvalidationEvents.PackageEvent]):
 * an app of the dual space added, removed, changed, suspended or unsuspended, PrismSpace's own components
 * there enabled by a repair, or its package replaced there. Registered once, by the state source.
 */
private fun registerProfilePackageInvalidation(context: Context, onEvent: (SpaceInvalidationEvents.PackageEvent, Int) -> Unit) {
    val launcherApps = context.getSystemService(android.content.pm.LauncherApps::class.java) ?: return
    val self = Users.current()
    fun forward(event: SpaceInvalidationEvents.PackageEvent, user: UserHandle) { if (user != self) onEvent(event, user.toId()) }
    val callback = object : android.content.pm.LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String, user: UserHandle) = forward(SpaceInvalidationEvents.PackageEvent.Removed, user)
        override fun onPackageAdded(packageName: String, user: UserHandle) = forward(SpaceInvalidationEvents.PackageEvent.Added, user)
        override fun onPackageChanged(packageName: String, user: UserHandle) = forward(SpaceInvalidationEvents.PackageEvent.Changed, user)
        override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) =
            forward(SpaceInvalidationEvents.PackageEvent.Available, user)
        override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) =
            forward(SpaceInvalidationEvents.PackageEvent.Unavailable, user)
        override fun onPackagesSuspended(packageNames: Array<out String>, user: UserHandle) =
            forward(SpaceInvalidationEvents.PackageEvent.Suspended, user)
        override fun onPackagesUnsuspended(packageNames: Array<out String>, user: UserHandle) =
            forward(SpaceInvalidationEvents.PackageEvent.Unsuspended, user)
    }
    runCatching { launcherApps.registerCallback(callback, android.os.Handler(android.os.Looper.getMainLooper())) }
        .onFailure { DiagnosticLog.w(SpaceStateRepository.TAG, "package invalidation unavailable", it) }
}
