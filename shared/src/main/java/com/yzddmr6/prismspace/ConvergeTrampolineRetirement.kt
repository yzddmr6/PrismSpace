package com.yzddmr6.prismspace

import android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED

/**
 * Owner-user retirement of the convergence trampoline, decided only from the component state the
 * system keeps in package-restrictions (readable and writable before the user is unlocked).
 * No preference file: startup must never touch credential-encrypted storage.
 */
internal object ConvergeTrampolineRetirement {

    sealed class Outcome {
        object AlreadyRetired : Outcome()
        object Retired : Outcome()
        data class Failed(val error: RuntimeException) : Outcome()
    }

    /** Only an explicit DISABLED counts as retired; DEFAULT, ENABLED and anything else need a disable. */
    fun needsDisable(componentState: Int): Boolean = componentState != COMPONENT_ENABLED_STATE_DISABLED

    /** Never throws: reading and writing the state both stay inside the catch, so startup goes on. */
    fun run(readState: () -> Int, disable: () -> Unit): Outcome = try {
        if (!needsDisable(readState())) Outcome.AlreadyRetired
        else {
            disable()
            Outcome.Retired
        }
    } catch (e: RuntimeException) {
        Outcome.Failed(e)
    }
}
