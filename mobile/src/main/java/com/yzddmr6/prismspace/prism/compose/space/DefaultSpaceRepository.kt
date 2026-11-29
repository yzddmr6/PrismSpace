package com.yzddmr6.prismspace.prism.compose.space

import android.content.Context
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import com.yzddmr6.prismspace.common.app.AppListProvider
import com.yzddmr6.prismspace.data.PrismAppInfo
import com.yzddmr6.prismspace.data.PrismAppListProvider
import com.yzddmr6.prismspace.data.ProfileAppsSnapshot
import com.yzddmr6.prismspace.mobile.R
import com.yzddmr6.prismspace.util.PrismLocale
import com.yzddmr6.prismspace.util.Users
import com.yzddmr6.prismspace.util.Users.Companion.toId

class DefaultSpaceRepository(private val appContext: Context) : SpaceRepository {
    private val provider get() = AppListProvider.getInstance<PrismAppListProvider>(appContext)
    private val stateRepository = SpaceStateRepository(appContext)
    // Space display names must follow the per-app language (Main + the profile default name).
    private val localized get() = PrismLocale.wrap(appContext)

    override fun spaces(): List<PrismSpace> = prismSpaces(mainSpace(), dualSpace())

    override fun mainSpace() =
        PrismSpace(MAIN_SPACE_ID, Users.parentProfile.toId(), PrismSpaceKind.Main, localized.getString(R.string.lz_space_main_name))

    override fun dualSpace(): PrismSpace? {
        val userId = dualSpaceUserId(Users.profile?.toId(), stateRepository.currentState()) ?: return null
        return PrismSpace(DUAL_SPACE_ID, userId, PrismSpaceKind.Dual,
            localized.getString(com.yzddmr6.prismspace.shared.R.string.default_space_name))
    }

    override fun usabilityOf(space: PrismSpace): SpaceUsability {
        if (space.kind == PrismSpaceKind.Main) return SpaceUsability.Usable
        return spaceUsabilityFromState(stateRepository.currentState(), space.userId)
    }

    override fun installedApps(space: PrismSpace): Collection<PrismAppInfo> = appsSnapshot(space).apps

    override fun appsSnapshot(space: PrismSpace): ProfileAppsSnapshot {
        // Resolve the real UserHandle from space.userId:
        // Main -> parentProfile; Dual -> the ownership primary, only while it is still that user.
        val handle = if (space.kind == PrismSpaceKind.Main) Users.parentProfile
                     else Users.profile?.takeIf { it.toId() == space.userId } ?: return ProfileAppsSnapshot(emptyList(), complete = false)
        return provider.installedAppsSnapshot(handle)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun appChanges() = callbackFlow<Set<Int>> {
        val source = provider
        val observer = object : AppListProvider.PackageChangeObserver<PrismAppInfo> {
            override fun onPackageUpdate(apps: Collection<PrismAppInfo>) { trySend(apps.map { it.user.toId() }.toSet()) }
            override fun onPackageRemoved(apps: Collection<PrismAppInfo>) { trySend(apps.map { it.user.toId() }.toSet()) }
        }
        source.registerObserver(observer)
        awaitClose { source.unregisterObserver(observer) }
    }.buffer(Channel.UNLIMITED).flowOn(Dispatchers.IO) // the consumer coalesces user IDs without dropping invalidations
}
