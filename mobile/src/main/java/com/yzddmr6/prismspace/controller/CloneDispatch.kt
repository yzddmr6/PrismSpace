package com.yzddmr6.prismspace.controller

import com.yzddmr6.prismspace.prism.compose.space.PrivilegedResolution
import com.yzddmr6.prismspace.prism.compose.space.PrivilegedTransport
import com.yzddmr6.prismspace.prism.compose.vm.PrismMode

/**
 * Single source of truth for which rung of PrismAppClones.cloneApp() fires.
 * The clone target is always a dual space (never the main space), so there is no parent-installer rung.
 */
enum class CloneRoute { SYSTEM_ENABLE, SHIZUKU, ROOT, FILE_SYNC }

data class CloneRuntimeReadiness(val shizukuReady: Boolean, val rootReady: Boolean)

/** Route-decision readiness from the live resolution (never from the rendering cache). */
fun cloneReadiness(resolution: PrivilegedResolution): CloneRuntimeReadiness {
	val transport = (resolution as? PrivilegedResolution.Ready)?.shell?.transport
	return CloneRuntimeReadiness(
		shizukuReady = transport == PrivilegedTransport.SHIZUKU,
		rootReady = transport == PrivilegedTransport.SU,
	)
}

data class CloneRoutePlan(
	val route: CloneRoute,
	val requestedEnhancedRoute: CloneRoute? = null,
) {
	val usedNormalFallback: Boolean get() = route == CloneRoute.FILE_SYNC && requestedEnhancedRoute != null
}

/**
 * Four-method clone model for a non-system user app cloned from main space to dual space:
 *  - ROOT      : `pm install-existing` via su (auto, needs root granted).
 *  - SHIZUKU   : installExistingPackage via privileged worker (auto, needs Shizuku authorized).
 *  - FILE_SYNC : transfer the APK into the dual space, user installs manually (no-privilege fallback).
 * The package-scheme installer route is unreachable for user apps under Android 16 managed
 * profiles, so normal mode uses file sync and foreground user confirmation instead.
 */
/** Batch clone method: the configured one, or normal preparation when the caller forbids privileged installs. */
fun batchCloneMode(preferred: PrismMode, forceNormalPreparation: Boolean): PrismMode =
	if (forceNormalPreparation) PrismMode.Normal else preferred

fun planCloneRoute(
	isSourceSystemApp: Boolean,
	mode: PrismMode,
	readiness: CloneRuntimeReadiness,
): CloneRoutePlan = when {
	isSourceSystemApp -> CloneRoutePlan(CloneRoute.SYSTEM_ENABLE)
	mode == PrismMode.Root && readiness.rootReady -> CloneRoutePlan(CloneRoute.ROOT, CloneRoute.ROOT)
	mode == PrismMode.Shizuku && readiness.shizukuReady -> CloneRoutePlan(CloneRoute.SHIZUKU, CloneRoute.SHIZUKU)
	mode == PrismMode.Root -> CloneRoutePlan(CloneRoute.FILE_SYNC, CloneRoute.ROOT)
	mode == PrismMode.Shizuku -> CloneRoutePlan(CloneRoute.FILE_SYNC, CloneRoute.SHIZUKU)
	else -> CloneRoutePlan(CloneRoute.FILE_SYNC)
}
