package com.yzddmr6.prismspace.prism.compose.vm

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yzddmr6.prismspace.prism.compose.space.SpaceStateRepository
import com.yzddmr6.prismspace.prism.compose.space.SpaceUnavailable
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.prism.compose.space.currentSpaceUnavailable
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.scan
import com.yzddmr6.prismspace.prism.compose.space.SpaceRepositoryProvider
import kotlinx.coroutines.flow.stateIn
import com.yzddmr6.prismspace.prism.transfer.TransferLedger
import com.yzddmr6.prismspace.prism.transfer.TransferLedgerRecord
import com.yzddmr6.prismspace.prism.transfer.currentDualUsability
import com.yzddmr6.prismspace.prism.transfer.VendorCloneNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Pure helpers

/** Returns true if the given MIME type is an image. */
internal fun isImageMime(mimeType: String?): Boolean =
    mimeType?.lowercase()?.startsWith("image/") == true

// ViewModel

/**
 * Main-space Files tab: sends picked files to the dual space (through the shared transfer sheet)
 * and lists this space's transfer ledger — files sent from here and files received here.
 * Ledger reads run on IO.
 */
class FilesViewModel(app: Application) : AndroidViewModel(app) {

    private val _history = MutableStateFlow<List<TransferLedgerRecord>>(emptyList())
    val history: StateFlow<List<TransferLedgerRecord>> = _history

    private val _vendorCloneNotice = MutableStateFlow(false)
    /** True only when a vendor CLONE profile (system-level dual apps) is positively identified. */
    val vendorCloneNotice: StateFlow<Boolean> = _vendorCloneNotice

    /** Why files cannot be sent to the dual space right now, with the state's primary action; null when they can. */
    val dualUnavailable: StateFlow<SpaceUnavailable?> = SpaceStateRepository(app).state
        .map { currentSpaceUnavailable(getApplication()) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, currentSpaceUnavailable(app))

    /**
     * Changes whenever the dual space's state or package lists change: the history rows' "still to
     * install" facts are re-read on it, not only when the record list itself changes.
     */
    val installFactsVersion: StateFlow<Int> = combine(
        SpaceStateRepository(app).state, packageChanges(SpaceRepositoryProvider.get(app)),
    ) { _, _ -> }.scan(0) { version, _ -> version + 1 }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    init { refresh() }

    fun refresh() {
        // Shown / back in front: one invalidation request; the send card's notice follows the state source.
        SpaceStateRepository(getApplication()).requestFromScreen("files")
        viewModelScope.launch {
            _history.value = withContext(Dispatchers.IO) { TransferLedger.load(getApplication()) }
            _vendorCloneNotice.value = withContext(Dispatchers.IO) { VendorCloneNotice.show(getApplication()) }
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { TransferLedger.clear(getApplication()) }
            refresh()
        }
    }

    fun removeRecord(id: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { TransferLedger.remove(getApplication(), id) }
            refresh()
        }
    }

    /** Fresh dual-space usability for the send-card gate — the same source as clone launch. */
    suspend fun dualUsability(): SpaceUsability = withContext(Dispatchers.IO) {
        currentDualUsability(getApplication())
    }

    /** An APK-suite row's install action: the dual-space install entry. */
    fun openInstallEntry(activity: android.app.Activity) = com.yzddmr6.prismspace.prism.failure.openInstallEntry(activity)
}
