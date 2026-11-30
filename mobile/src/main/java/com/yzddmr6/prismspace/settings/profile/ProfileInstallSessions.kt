package com.yzddmr6.prismspace.settings.profile

import android.net.Uri
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The install sessions the entry started, by package: at most one per package, from the tap until
 * its result. A second tap while one runs is ignored (it never replaces the running session), and
 * [busy] is what the install buttons render as their in-progress state.
 */
internal class InstallSessions {
    /** What we know about a session we started, kept until its result arrives. The timing is the only
     *  way to tell a vendor installer's own refusal from a real user cancel: both report
     *  `INSTALL_FAILED_ABORTED: User rejected permissions`. */
    class Session(val label: String) {
        @Volatile var apks: List<Uri> = emptyList()
        /** The copied set's version, read from its base APK; null = unreadable. */
        @Volatile var expectedVersion: Long? = null
        @Volatile var sessionId: Int = -1
        /** elapsedRealtime when the confirm activity was launched; null until then. */
        @Volatile var pendingAt: Long? = null
        /** "<package>/<versionName>" of the confirmation activity, for diagnostics and the dialog. */
        @Volatile var installerLabel: String? = null
        /** The screen whose tap started the install: the confirmation waits for it to be in front. */
        @Volatile var host: java.lang.ref.WeakReference<android.app.Activity>? = null
    }

    private val sessions = ConcurrentHashMap<String, Session>()
    private val busyState = MutableStateFlow<Set<String>>(emptySet())
    val busy: StateFlow<Set<String>> = busyState.asStateFlow()

    /** Starts the session of [pkg]; null when one is already running for it. */
    fun begin(pkg: String, label: String): Session? {
        val session = Session(label)
        if (sessions.putIfAbsent(pkg, session) != null) return null
        publish()
        return session
    }

    operator fun get(pkg: String): Session? = sessions[pkg]

    /** Ends the session of [pkg] (its result arrived, or it could not start). */
    fun finish(pkg: String): Session? = sessions.remove(pkg).also { publish() }

    /** Sessions whose confirmation was shown but whose system session is gone without a result. */
    fun stale(isAlive: (Int) -> Boolean): List<String> =
        sessions.filter { (_, s) -> s.pendingAt != null && s.sessionId >= 0 && !isAlive(s.sessionId) }.keys.toList()

    private fun publish() { busyState.value = sessions.keys.toSet() }
}

/**
 * The install that sent the user to the system "install unknown apps" page. When the entry resumes,
 * a granted permission continues that install without another tap; a missing one is explained once.
 */
internal class UnknownSourcesResume {
    data class Waiting(val pkg: String, val label: String)

    sealed interface Step {
        data class Continue(val pkg: String, val label: String) : Step
        data class Remind(val pkg: String, val label: String) : Step
    }

    private var waiting: Waiting? = null
    private var reminded = false

    @Synchronized fun await(pkg: String, label: String) {
        waiting = Waiting(pkg, label)
        reminded = false
    }

    /** On every resume of the entry: what to do about the waiting install, if any. */
    @Synchronized fun onResume(granted: Boolean): Step? {
        val current = waiting ?: return null
        if (granted) {
            waiting = null
            return Step.Continue(current.pkg, current.label)
        }
        if (reminded) return null
        reminded = true
        return Step.Remind(current.pkg, current.label)
    }
}
