package com.yzddmr6.prismspace.prism.launch

import android.content.Context

/** Release twin of the debug-only switch: the direct route is never forced to fail, and nothing can toggle it. */
internal object LaunchDebugSwitch {
    @Suppress("UNUSED_PARAMETER")
    fun forcesDirectFailure(context: Context): Boolean = false
}
