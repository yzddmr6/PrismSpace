package com.yzddmr6.prismspace.space

import android.content.Context
import android.os.UserHandle
import android.os.UserManager
import com.yzddmr6.prismspace.analytics.DiagnosticLog

/**
 * The identity of one dual space: the platform user serial number, which differs for a profile
 * deleted and created again even when Android reuses the user id. Records that belong to a space
 * (pending installs, outgoing APK suites) carry it, so they stop matching once that space is gone.
 */
object SpaceIdentity {
    /** Serial of [profile]; null when the platform cannot answer (no such user, or the query failed). */
    @JvmStatic fun serialOf(context: Context, profile: UserHandle): Long? = runCatching {
        context.getSystemService(UserManager::class.java)!!.getSerialNumberForUser(profile)
    }.onFailure { DiagnosticLog.w(TAG, "user serial unreadable", it) }.getOrNull()?.takeIf { it >= 0 }

    /** Whether a record stamped [recorded] belongs to the space whose identity is [current]: only a
     *  definite match is "yes"; a record or a space without a known identity is never a match. */
    @JvmStatic fun matches(recorded: Long?, current: Long?): Boolean = recorded != null && recorded == current

    private const val TAG = "Prism.SpaceIdentity"
}
