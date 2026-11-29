package com.yzddmr6.prismspace.bridge

import android.os.Bundle
import android.os.Parcelable
import kotlinx.parcelize.IgnoredOnParcel
import kotlinx.parcelize.Parcelize

sealed interface BridgeCommand<R> : Parcelable {
    val id: String
    fun encodeResult(result: R, out: Bundle)
    fun decodeResult(src: Bundle): R
}

sealed interface ProfileCommand<R> : BridgeCommand<R>
sealed interface ParentCommand<R> : BridgeCommand<R>
sealed interface DestinationCommand<R> : BridgeCommand<R>

@Parcelize
data object Ping : ProfileCommand<Boolean> {
    @IgnoredOnParcel
    override val id = "profile.ping"
    override fun encodeResult(result: Boolean, out: Bundle) = out.putBoolean(RESULT, result)
    override fun decodeResult(src: Bundle) = src.getBoolean(RESULT)
}

@Parcelize
data class SetAppFrozen(val packageName: String, val frozen: Boolean) : ProfileCommand<Boolean> {
    @IgnoredOnParcel
    override val id = "app.set_frozen"
    override fun encodeResult(result: Boolean, out: Bundle) = out.putBoolean(RESULT, result)
    override fun decodeResult(src: Bundle) = src.getBoolean(RESULT)
}

@Parcelize
data class SetPackageSuspended(val packageName: String, val suspended: Boolean) : ProfileCommand<Boolean> {
    @IgnoredOnParcel
    override val id = "app.set_suspended"
    override fun encodeResult(result: Boolean, out: Bundle) = out.putBoolean(RESULT, result)
    override fun decodeResult(src: Bundle) = src.getBoolean(RESULT)
}

@Parcelize
data class SetPackagesFrozen(val packageNames: List<String>, val frozen: Boolean) : ProfileCommand<Array<String>> {
    @IgnoredOnParcel
    override val id = "app.set_many_frozen"
    override fun encodeResult(result: Array<String>, out: Bundle) = out.putStringArray(RESULT, result)
    override fun decodeResult(src: Bundle): Array<String> =
        requireNotNull(src.getStringArray(RESULT)) { "Missing failed-package result for $id" }
}

@Parcelize
data class EnsureAppFreeToLaunch(val packageName: String) : ProfileCommand<String> {
    @IgnoredOnParcel
    override val id = "app.ensure_free_to_launch"
    override fun encodeResult(result: String, out: Bundle) = out.putString(RESULT, result)
    override fun decodeResult(src: Bundle): String =
        requireNotNull(src.getString(RESULT)) { "Missing launch-readiness result for $id" }
}

/** Profile side: remembers one launch request under [nonce] (memory only, one use, short-lived). The
 *  dual space's relay page starts [packageName] only for a nonce registered here; [entryAction] is the
 *  package's profile-side action entry when it has no launcher activity. False = fields refused. */
@Parcelize
data class RegisterLaunchRelay(val nonce: String, val packageName: String, val entryAction: String?) : ProfileCommand<Boolean> {
    @IgnoredOnParcel
    override val id = "app.register_launch_relay"
    override fun encodeResult(result: Boolean, out: Bundle) = out.putBoolean(RESULT, result)
    override fun decodeResult(src: Bundle) = src.getBoolean(RESULT)
}

/** Profile side: waits (server-bounded) for the relay page to settle [nonce]; a request still unused at the
 *  deadline is withdrawn so it can never start later. Returns the relay status code. */
@Parcelize
data class AwaitLaunchRelay(val nonce: String) : ProfileCommand<String> {
    @IgnoredOnParcel
    override val id = "app.await_launch_relay"
    override fun encodeResult(result: String, out: Bundle) = out.putString(RESULT, result)
    override fun decodeResult(src: Bundle): String =
        requireNotNull(src.getString(RESULT)) { "Missing launch-relay status for $id" }
}

/** Single audit surface for stable wire identifiers and protocol tests. */
object BridgeCommandCatalog {
    val all: List<BridgeCommand<*>> = listOf(
        Ping,
        SetAppFrozen("example", true),
        SetPackageSuspended("example", true),
        SetPackagesFrozen(listOf("example"), true),
        EnsureAppFreeToLaunch("example"),
        RegisterLaunchRelay("0123456789abcdef0123456789abcdef", "example", null),
        AwaitLaunchRelay("0123456789abcdef0123456789abcdef"),
    ) + FILE_BRIDGE_COMMAND_SAMPLES + SPACE_AND_SHORTCUT_COMMAND_SAMPLES + DIAGNOSTICS_COMMAND_SAMPLES +
        SYSTEM_APP_COMMAND_SAMPLES + TRANSFER_COMMAND_SAMPLES + SPACE_LIFECYCLE_COMMAND_SAMPLES
}

internal const val RESULT = "result"
