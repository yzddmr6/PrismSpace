package com.yzddmr6.prismspace.bridge

import android.content.Context
import com.yzddmr6.prismspace.controller.PrismAppControl
import com.yzddmr6.prismspace.engine.PrismManager
import com.yzddmr6.prismspace.data.MobileAppListPort
import com.yzddmr6.prismspace.prism.launch.LaunchRelay
import com.yzddmr6.prismspace.prism.service.MobileFileBridgePort
import com.yzddmr6.prismspace.shortcut.MobileShortcutPort
import com.yzddmr6.prismspace.util.PseudoContentProvider

internal object MobileAppControlPort : AppControlPort {
    override fun setAppFrozen(context: Context, packageName: String, frozen: Boolean) =
        PrismAppControl.setAppFrozenLocally(context, packageName, frozen)

    override fun setPackageSuspended(context: Context, packageName: String, suspended: Boolean) =
        PrismAppControl.setPackagesSuspended(context, arrayOf(packageName), suspended).isEmpty()

    override fun setPackagesFrozen(
        context: Context,
        packageNames: List<String>,
        frozen: Boolean,
    ) = PrismAppControl.setPackagesFrozenLocally(context, packageNames, frozen)

    override fun ensureAppFreeToLaunch(context: Context, packageName: String) =
        PrismManager.ensureAppFreeToLaunch(context, packageName)

    override fun registerLaunchRelay(context: Context, nonce: String, packageName: String, entryAction: String?) =
        LaunchRelay.register(nonce, packageName, entryAction)

    override fun awaitLaunchRelay(context: Context, nonce: String) = LaunchRelay.await(nonce)
}

class MobileBridgePortsProvider : PseudoContentProvider() {
    override fun onCreate(): Boolean {
        BridgePortsContributors.register { builder ->
            builder.appControl(MobileAppControlPort)
            builder.fileBridge(MobileFileBridgePort)
            builder.appList(MobileAppListPort)
            builder.shortcut(MobileShortcutPort)
        }
        return true
    }
}
