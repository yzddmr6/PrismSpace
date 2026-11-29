package com.yzddmr6.prismspace.bridge

import android.content.Context
import android.os.Bundle
import com.yzddmr6.prismspace.shuttle.ShuttleOutcome
import com.yzddmr6.prismspace.shuttle.ShuttleProvider
import com.yzddmr6.prismspace.util.UserHandles
import kotlinx.parcelize.IgnoredOnParcel
import kotlinx.parcelize.Parcelize

/**
 * The dual space asks the main space to reach it: the main space runs its own health ping into
 * [profileUserId] and answers whether it got through. The profile-side "connection restored" line
 * is shown only on this answer — the direction the main space depends on — never on the dual
 * space's own view of the grants.
 */
@Parcelize
data class QueryMainSpaceReachesProfile(val profileUserId: Int) : ParentCommand<Boolean> {
    @IgnoredOnParcel
    override val id = "space.query_main_reaches_profile"
    override fun encodeResult(result: Boolean, out: Bundle) = out.putBoolean(RESULT, result)
    override fun decodeResult(src: Bundle) = src.getBoolean(RESULT)
}

internal object SpaceLifecycleOperations {
    /** Main-space side of [QueryMainSpaceReachesProfile]: a real ping, not a cached health entry. */
    fun mainSpaceReachesProfile(context: Context, profileUserId: Int): Boolean {
        val ping = ShuttleProvider.health(context, UserHandles.of(profileUserId)).ping
        return ping is ShuttleOutcome.Value && ping.value == true
    }
}

internal val SPACE_LIFECYCLE_COMMAND_SAMPLES: List<BridgeCommand<*>> = listOf(
    QueryMainSpaceReachesProfile(10),
)
