package com.yzddmr6.prismspace.prism.compose.nav

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.yzddmr6.prismspace.analytics.DiagnosticLog

/** Whether [activity] is resumed now, from its own lifecycle; null when it has none to read. */
internal fun isResumed(activity: Activity): Boolean? =
    (activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED)

/**
 * The one way a flow continuation that follows an asynchronous wait (creation finished, the installer's
 * confirmation is ready) acts (foreground-conduct design D7): at once when [activity] — the screen the
 * user started the flow from — is resumed; otherwise when that activity is next resumed, so the user lands
 * on the result when they come back. Nothing is ever started from the background. A continuation whose
 * activity is destroyed before it resumes is dropped (logged). A null [activity] — the screen was never
 * known — acts at once, logged. Main thread only.
 */
fun whenResumed(activity: Activity?, what: String, action: () -> Unit) {
    when {
        activity == null -> {
            DiagnosticLog.w(TAG, "continuation what=$what has no screen to wait for; acting at once")
            action()
        }
        isResumed(activity) != false -> action()
        activity.isFinishing || activity.isDestroyed ->
            DiagnosticLog.w(TAG, "continuation dropped what=$what activity=${activity.javaClass.simpleName} finishing")
        else -> {
            DiagnosticLog.i(TAG, "continuation deferred what=$what until ${activity.javaClass.simpleName} resumes")
            val app = activity.application
            app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(a: Activity) {
                    if (a !== activity) return
                    app.unregisterActivityLifecycleCallbacks(this)
                    DiagnosticLog.i(TAG, "continuation resumed what=$what")
                    action()
                }
                override fun onActivityDestroyed(a: Activity) {
                    if (a !== activity) return
                    app.unregisterActivityLifecycleCallbacks(this)
                    DiagnosticLog.w(TAG, "continuation dropped what=$what activity destroyed before resuming")
                }
                override fun onActivityCreated(a: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(a: Activity) = Unit
                override fun onActivityPaused(a: Activity) = Unit
                override fun onActivityStopped(a: Activity) = Unit
                override fun onActivitySaveInstanceState(a: Activity, outState: Bundle) = Unit
            })
        }
    }
}

private const val TAG = "Prism.Continuation"
