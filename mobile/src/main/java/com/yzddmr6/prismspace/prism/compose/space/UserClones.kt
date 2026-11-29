package com.yzddmr6.prismspace.prism.compose.space

import com.yzddmr6.prismspace.data.PrismAppInfo

/**
 * A dual-space package is the user's 分身: any third-party package, or a system package the
 * profile-side policy makes available by the user's choice. Never a main-space marker.
 */
internal fun isUserClone(isSystem: Boolean, policyEnabled: Boolean): Boolean = !isSystem || policyEnabled

internal fun PrismAppInfo.countsAsUserClone(selfPackage: String): Boolean =
    isInstalled && packageName != selfPackage && isUserClone(isSystem, isPolicyEnabled)

/**
 * The 分身 the app counts (Home overview, Settings, the deletion statement): a user clone that is shown
 * as enabled (enabled, and not a system package the policy keeps out of the space). The same facts are
 * read in the parent from the bridge snapshot and inside the dual space from its own package list.
 */
internal fun isCountedClone(
    installed: Boolean, isSelf: Boolean, isSystem: Boolean, enabled: Boolean, policyEnabled: Boolean, policyHidden: Boolean,
): Boolean = installed && !isSelf && enabled && !(isSystem && policyHidden) && isUserClone(isSystem, policyEnabled)

internal fun PrismAppInfo.isCountedClone(selfPackage: String): Boolean = isCountedClone(
    installed = isInstalled, isSelf = packageName == selfPackage, isSystem = isSystem, enabled = enabled,
    policyEnabled = isPolicyEnabled, policyHidden = isHiddenSysPrismAppTreatedAsDisabled,
)
