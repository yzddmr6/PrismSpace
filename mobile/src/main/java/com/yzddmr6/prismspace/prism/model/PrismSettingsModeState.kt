package com.yzddmr6.prismspace.prism.model

import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.prism.compose.vm.StringResolver

data class PrismSettingsModeState(
    val normal: PrismModeCard,
    val shizukuAdb: PrismModeCard,
    val root: PrismModeCard,
) {
    companion object {
        fun from(
            shizuku: PrismShizukuAdbStatus,
            root: PrismRootStatus,
            res: StringResolver,
        ): PrismSettingsModeState = PrismSettingsModeState(
            normal = PrismModeCard(
                title = res(R.string.lz_vm_mode_normal_title, emptyArray()),
                status = res(R.string.lz_vm_mode_normal_status, emptyArray()),
                unavailable = null,
            ),
            shizukuAdb = PrismModeCard(
                title = res(R.string.lz_vm_mode_shizuku_title, emptyArray()),
                status = res(shizuku.labelRes, emptyArray()),
                unavailable = when (shizuku) {
                    PrismShizukuAdbStatus.Ready -> null
                    PrismShizukuAdbStatus.WaitingAuthorization -> R.string.lz_vm_mode_shizuku_summary_waiting
                    PrismShizukuAdbStatus.NotRunning -> R.string.lz_vm_mode_shizuku_summary_not_running
                    PrismShizukuAdbStatus.NotInstalled -> R.string.lz_vm_mode_shizuku_summary_not_installed
                }?.let { res(it, emptyArray()) },
            ),
            root = PrismModeCard(
                title = res(R.string.lz_vm_mode_root_title, emptyArray()),
                status = res(root.labelRes, emptyArray()),
                // Only a refused request is known to make Root unselectable; an unchecked Root is asked on the tap.
                unavailable = if (root == PrismRootStatus.Unavailable) res(R.string.lz_vm_mode_root_summary_unavailable, emptyArray()) else null,
            ),
        )
    }
}

/**
 * One mode as the mode sheet shows it. What the mode does is fixed copy; [unavailable] says why it
 * cannot be selected right now and how to get it, or is null when a tap selects it.
 */
data class PrismModeCard(
    val title: String,
    val status: String,
    val unavailable: String?,
)

enum class PrismShizukuAdbStatus(val labelRes: Int) {
    NotInstalled(R.string.lz_vm_shizuku_status_not_installed),
    NotRunning(R.string.lz_vm_shizuku_status_not_running),
    WaitingAuthorization(R.string.lz_vm_shizuku_status_waiting),
    Ready(R.string.lz_vm_shizuku_status_ready),
}

enum class PrismRootStatus(val labelRes: Int) {
    NotDetected(R.string.lz_vm_root_status_not_detected),
    Unavailable(R.string.lz_vm_root_status_unavailable),
    AvailableButDisabled(R.string.lz_vm_root_status_available_disabled),
    Enabled(R.string.lz_vm_root_status_enabled),
}
