package com.yzddmr6.prismspace.controller

import com.yzddmr6.prismspace.prism.compose.vm.testZhResolver
import com.yzddmr6.prismspace.prism.service.TransferDirection
import com.yzddmr6.prismspace.prism.transfer.ApkSuiteState
import com.yzddmr6.prismspace.prism.transfer.RowActionKind
import com.yzddmr6.prismspace.prism.transfer.TransferKind
import com.yzddmr6.prismspace.prism.transfer.TransferLedgerCodec
import com.yzddmr6.prismspace.prism.transfer.TransferLedgerRecord
import com.yzddmr6.prismspace.prism.transfer.TransferRole
import com.yzddmr6.prismspace.prism.transfer.transferRowModel
import com.yzddmr6.prismspace.space.SpaceIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F15: records belong to one dual space; a deleted-and-recreated space never inherits them. */
class SpaceIdentityRecordsTest {

    @Test fun pendingInstallsAreScopedToTheSpaceIdentity() {
        val entries = PreparationEntries.entriesOf(setOf("a.pkg"), space = 11) +
            PreparationEntries.entriesOf(setOf("b.pkg"), space = 12) +
            setOf("legacy.pkg")                      // written without identity: never pending
        assertEquals(setOf("a.pkg"), PreparationEntries.packagesOf(entries, 11))
        assertEquals(setOf("b.pkg"), PreparationEntries.packagesOf(entries, 12))
        assertEquals(emptySet<String>(), PreparationEntries.packagesOf(entries, 13))
    }

    @Test fun onlyADefiniteIdentityMatchIsTheSameSpace() {
        assertTrue(SpaceIdentity.matches(11, 11))
        assertFalse(SpaceIdentity.matches(11, 12))
        assertFalse(SpaceIdentity.matches(null, 11))
        assertFalse(SpaceIdentity.matches(11, null))
    }

    @Test fun theLedgerKeepsTheIdentityAndOldRowsDecodeAsUnknown() {
        val record = suite(spaceSerial = 42)
        assertEquals(42L, TransferLedgerCodec.decode(TransferLedgerCodec.encode(record), true) { "n" }.spaceSerial)
        val old = TransferLedgerCodec.encode(record).filterKeys { it != "space" }
        assertNull(TransferLedgerCodec.decode(old, true) { "n" }.spaceSerial)
    }

    @Test fun noInstallIsOfferedForAnotherOrAnUnknownSpace() {
        for (state in listOf(ApkSuiteState.SpaceGone, ApkSuiteState.TargetUnknown)) {
            assertNull(transferRowModel(suite(null), testZhResolver, currentIsParent = true, apkState = state).primary)
        }
        assertEquals(RowActionKind.ContinueInstall,
            transferRowModel(suite(1), testZhResolver, currentIsParent = true, apkState = ApkSuiteState.Pending).primary?.kind)
    }

    private fun suite(spaceSerial: Long?) = TransferLedgerRecord(
        id = "s", displayName = "App", mime = "application/vnd.android.package-archive", sizeBytes = null,
        contentUri = null, relativePath = null, direction = TransferDirection.ToProfile, role = TransferRole.Sent,
        kind = TransferKind.ApkSuite, packageName = "a.pkg", apkUris = emptyList(), timeMillis = 1L, legacy = false,
        spaceSerial = spaceSerial,
    )
}
