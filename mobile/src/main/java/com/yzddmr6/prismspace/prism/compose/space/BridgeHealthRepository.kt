package com.yzddmr6.prismspace.prism.compose.space

import android.content.Context
import android.os.SystemClock
import android.os.UserHandle
import com.yzddmr6.prismspace.analytics.DiagnosticLog
import com.yzddmr6.prismspace.shuttle.ShuttleHealth
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.shuttle.ShuttleProvider
import com.yzddmr6.prismspace.util.Users.Companion.toId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet

/** What one measurement did to the store. */
internal enum class HealthWrite {
    Written,
    /** A transient failure after a healthy sample: the last-known-good entry was kept (debounce). */
    HeldLastGood,
    /** The probe got no answer and this profile never answered in this process: no sample, "checking". */
    NotASample,
}

internal class SpaceBridgeHealthStore(
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    private data class Entry(val health: ShuttleHealth, val updatedAtMs: Long)

    private val entries = ConcurrentHashMap<Int, Entry>()
    private val failureStreaks = ConcurrentHashMap<Int, Int>()
    /** Profiles whose probe was answered (success or failure) at least once in this process. */
    private val answered = ConcurrentHashMap.newKeySet<Int>()
    private val availabilityListeners = CopyOnWriteArraySet<(Int, Boolean) -> Unit>()

    fun update(health: ShuttleHealth, nowMs: Long): HealthWrite {
        // "No answer" without any sample is not evidence of a broken connection (a cold dual-space
        // process takes longer than the probe bound): nothing is written, the space reads as checking.
        if (health.isUnanswered() && health.profileId !in answered) return HealthWrite.NotASample
        if (health.ping is ShuttleOutcome.Value || (!health.isUnanswered() && health.running && health.unlocked && !health.quietMode))
            answered += health.profileId
        val previous = entries[health.profileId]
        if (health.isTransientBridgeFailure() && previous?.health?.available == true) {
            // A single transient failure (freeze blip, MIUI acquisition denial, cold-start race)
            // must not poison the cache: keep the last-known-good entry and freshen its timestamp,
            // so the next TTL window re-verifies instead of flapping the UI.
            val streak = (failureStreaks[health.profileId] ?: 0) + 1
            failureStreaks[health.profileId] = streak
            if (streak < DOWN_AFTER_CONSECUTIVE_FAILURES) {
                entries[health.profileId] = Entry(previous.health, nowMs)
                return HealthWrite.HeldLastGood
            }
        }
        failureStreaks[health.profileId] = 0
        val old = entries.put(health.profileId, Entry(health, nowMs))
        if (old == null || nowMs - old.updatedAtMs > ttlMs || old.health.available != health.available) {
            availabilityListeners.forEach { it(health.profileId, health.available) }
        }
        return HealthWrite.Written
    }

    /**
     * The answer of a probe that had timed out ([probeStartedAtMs]) arrived: the event a checking
     * space waits for. Ignored when a newer measurement was written since that probe started.
     */
    fun updateLate(health: ShuttleHealth, probeStartedAtMs: Long, nowMs: Long): HealthWrite? {
        val current = entries[health.profileId]
        if (current != null && current.updatedAtMs >= probeStartedAtMs) return null
        return update(health, nowMs)
    }

    fun cached(profileId: Int, nowMs: Long): ShuttleHealth? {
        val entry = entries[profileId] ?: return null
        return if (nowMs - entry.updatedAtMs <= ttlMs) entry.health else null
    }

    fun invalidate(profileId: Int) {
        entries.remove(profileId)
        failureStreaks.remove(profileId)
    }

    fun clear() {
        entries.clear()
        failureStreaks.clear()
        answered.clear()
    }

    fun addAvailabilityListener(listener: (Int, Boolean) -> Unit) {
        availabilityListeners += listener
    }

    companion object {
        const val DEFAULT_TTL_MS = 10_000L
        const val DOWN_AFTER_CONSECUTIVE_FAILURES = 2
        private const val TAG = "Prism.BridgeHealth"
    }
}


internal object SpaceBridgeHealthStores {
    val app = SpaceBridgeHealthStore()
}

internal class BridgeHealthRepository(
    private val appContext: Context,
    private val store: SpaceBridgeHealthStore = SpaceBridgeHealthStores.app,
    private val nowMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    fun cachedHealth(profile: UserHandle): ShuttleHealth? =
        store.cached(profile.toId(), nowMs())

    /** Returns the effective health after debounce: a held transient failure yields the
     *  last-known-good entry, so state classification never sees a single blip; null while the
     *  profile never answered and this probe got no answer either ("checking", not "disconnected").
     *  A late answer to this probe is written when it arrives, which re-classifies the space through
     *  the store's availability listeners. The raw measurement is always logged for diagnostics. */
    fun refreshHealth(profile: UserHandle): ShuttleHealth? {
        val startedAt = nowMs()
        val health = ShuttleProvider.health(appContext, profile, onLateHealth = { late ->
            val write = store.updateLate(late, startedAt, nowMs())
            DiagnosticLog.i(TAG, "bridge health late answer ${late.diagnosticLine()} write=${write ?: "superseded"}")
        })
        val write = store.update(health, nowMs())
        // A state snapshot: written only when the measured health (or the debounce verdict) changed.
        DiagnosticLog.onChange(TAG, "bridge_health:${health.profileId}", "bridge health refreshed ${health.diagnosticLine()} write=$write")
        return when (write) {
            HealthWrite.Written -> health
            HealthWrite.HeldLastGood -> store.cached(profile.toId(), nowMs()) ?: health
            HealthWrite.NotASample -> null
        }
    }

    fun invalidate(profile: UserHandle) {
        store.invalidate(profile.toId())
    }

    private companion object {
        const val TAG = "Prism.BridgeHealth"
    }
}
