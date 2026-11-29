package com.yzddmr6.prismspace.prism.compose.vm

import android.content.pm.ApplicationInfo
import com.yzddmr6.prismspace.bridge.MAX_SYSTEM_APP_SELECTION_CHANGES
import com.yzddmr6.prismspace.bridge.SystemAppChoice
import com.yzddmr6.prismspace.bridge.SystemAppOverrideChange
import com.yzddmr6.prismspace.bridge.SystemAppSelectionEntry
import com.yzddmr6.prismspace.controller.chunkSelection
import com.yzddmr6.prismspace.prism.compose.space.SpaceUsability
import com.yzddmr6.prismspace.provisioning.SelectionStatus
import com.yzddmr6.prismspace.provisioning.SystemAppOverride
import com.yzddmr6.prismspace.provisioning.SystemAppTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemAppPickerTest {

    private fun candidate(pkg: String, inDefault: Boolean, target: SystemAppTarget?) =
        SystemAppCandidate(pkg, pkg, inDefault, target)

    private val camera = candidate("com.android.camera", inDefault = true, target = SystemAppTarget.Unavailable)
    private val browser = candidate("com.android.browser", inDefault = true, target = SystemAppTarget.Unavailable)
    private val mms = candidate("com.android.mms", inDefault = false, target = SystemAppTarget.Unavailable)
    private val market = candidate("com.xiaomi.market", inDefault = false, target = SystemAppTarget.Available)

    @Test fun pendingPreselectsTheDefaultSet() {
        val checked = preselectedSystemApps(SelectionStatus.Pending, listOf(camera, browser, mms, market))
        assertEquals(setOf("com.android.camera", "com.android.browser"), checked)
        assertEquals(checked, preselectedSystemApps(null, listOf(camera, browser, mms, market)))
    }

    @Test fun laterVisitsPreselectTheCurrentTarget() {
        for (status in listOf(SelectionStatus.Deferred, SelectionStatus.Confirmed)) {
            assertEquals(setOf("com.xiaomi.market"), preselectedSystemApps(status, listOf(camera, browser, mms, market)))
        }
    }

    @Test fun commitRecordsOnlyDeviationsFromTheRuleResult() {
        val commit = commitSelection(SelectionStatus.Confirmed, listOf(camera, browser, mms, market),
            checked = setOf("com.android.camera", "com.xiaomi.market"))
        val choices = commit.changes.associate { it.pkg to it.choice }
        assertEquals(SystemAppChoice.Clear, choices["com.android.camera"])       // default ∧ checked
        assertEquals(SystemAppChoice.Disabled, choices["com.android.browser"])   // default unchecked → explicit removal
        assertEquals(SystemAppChoice.Clear, choices["com.android.mms"])          // non-default unchecked
        assertEquals(SystemAppChoice.Enabled, choices["com.xiaomi.market"])      // non-default checked
        assertTrue(commit.prepare.isEmpty())
    }

    @Test fun deferredToConfirmWritesDisabledForUncheckedDefaults() {
        // A seeded space (Deferred) confirming the page: unchecking a default must stick as Disabled.
        val commit = commitSelection(SelectionStatus.Confirmed, listOf(camera), checked = emptySet())
        assertEquals(listOf(SystemAppOverrideChange("com.android.camera", SystemAppChoice.Disabled)), commit.changes)
    }

    @Test fun untouchedCandidatesAreNotSentSoUserFreezesSurvive() {
        // A user-frozen camera is still Available (pre-checked); confirming without touching it must not
        // force-converge (and thereby thaw) it. Toggled packages and stale overrides are still sent.
        val frozenCamera = SystemAppCandidate("com.android.camera", "camera", inDefault = true, target = SystemAppTarget.Available)
        val seededMms = SystemAppCandidate("com.android.mms", "mms", inDefault = false, target = SystemAppTarget.Unavailable,
            override = SystemAppOverride.Disabled)
        val candidates = listOf(frozenCamera, seededMms, market)
        val preselected = preselectedSystemApps(SelectionStatus.Confirmed, candidates)
        assertEquals(setOf("com.android.camera", "com.xiaomi.market"), preselected)

        val untouched = commitSelection(SelectionStatus.Confirmed, candidates, checked = preselected, preselected = preselected)
        assertEquals(listOf(SystemAppOverrideChange("com.android.mms", SystemAppChoice.Clear),
            SystemAppOverrideChange("com.xiaomi.market", SystemAppChoice.Enabled)), untouched.changes)

        val toggled = commitSelection(SelectionStatus.Confirmed, candidates, checked = preselected - "com.android.camera",
            preselected = preselected)
        assertTrue(SystemAppOverrideChange("com.android.camera", SystemAppChoice.Disabled) in toggled.changes)
    }

    @Test fun preinstallsAreStagedOnlyWhenChecked() {
        val commit = commitSelection(SelectionStatus.Confirmed, emptyList(), emptySet(), preinstalledChecked = setOf("com.miui.gallery"))
        assertEquals(listOf("com.miui.gallery"), commit.prepare)
    }

    @Test fun selectionsAreChunkedToTheBridgeBound() {
        val changes = List(MAX_SYSTEM_APP_SELECTION_CHANGES * 2 + 1) { SystemAppOverrideChange("p$it", SystemAppChoice.Clear) }
        val chunks = chunkSelection(changes)
        assertEquals(3, chunks.size)
        assertTrue(chunks.all { it.size <= MAX_SYSTEM_APP_SELECTION_CHANGES })
        assertEquals(changes, chunks.flatten())
        assertEquals(listOf(emptyList<SystemAppOverrideChange>()), chunkSelection(emptyList()))   // "Later" still finishes.
    }

    @Test fun bridgeFailureNeverAdvancesStatus() {
        val ready = SystemAppPickerReducer.loaded(SystemAppPickerUiState(), SelectionStatus.Pending, listOf(camera), emptyList())
        val submitting = SystemAppPickerReducer.submitting(ready)
        assertEquals(SystemAppPickerPhase.Submitting, submitting.phase)
        val failed = SystemAppPickerReducer.committed(submitting, success = false, error = "bridge down", confirmedStatus = SelectionStatus.Confirmed)
        assertEquals(SystemAppPickerPhase.Ready, failed.phase)
        assertEquals(SelectionStatus.Pending, failed.status)
        assertEquals("bridge down", failed.error)
        val done = SystemAppPickerReducer.committed(submitting, success = true, error = null, confirmedStatus = SelectionStatus.Confirmed)
        assertEquals(SystemAppPickerPhase.Done, done.phase)
        assertEquals(SelectionStatus.Confirmed, done.status)
    }

    /** B6: 稍后 never traps the user, whether or not the space answered the deferral. */
    @Test fun laterAlwaysLeavesAndRecordsDeferralOnlyWhenStored() {
        val ready = SystemAppPickerReducer.loaded(SystemAppPickerUiState(), SelectionStatus.Pending, listOf(camera), emptyList())
        val submitting = SystemAppPickerReducer.submitting(ready)
        val unreachable = SystemAppPickerReducer.left(submitting, recorded = false)
        assertEquals(SystemAppPickerPhase.Done, unreachable.phase)
        assertEquals(SelectionStatus.Pending, unreachable.status)
        assertEquals(null, unreachable.error)
        val stored = SystemAppPickerReducer.left(submitting, recorded = true)
        assertEquals(SystemAppPickerPhase.Done, stored.phase)
        assertEquals(SelectionStatus.Deferred, stored.status)
        // Not loaded at all (space paused when opened): leaving needs nothing from the space.
        val notReady = SystemAppPickerUiState(phase = SystemAppPickerPhase.NotReady("Suspended"))
        assertEquals(SystemAppPickerPhase.Done, SystemAppPickerReducer.left(notReady, recorded = false).phase)
    }

    /** B6: the page follows the space while it is open. */
    @Test fun pageReactsToSpaceStateChanges() {
        val notReady = SystemAppPickerUiState(phase = SystemAppPickerPhase.NotReady("Suspended"))
        assertEquals(SpaceChangeReaction.Reload, SystemAppPickerReducer.onSpaceUsability(notReady, SpaceUsability.Usable))
        assertEquals(SpaceChangeReaction.None, SystemAppPickerReducer.onSpaceUsability(notReady, SpaceUsability.Suspended))
        val ready = SystemAppPickerReducer.loaded(SystemAppPickerUiState(), SelectionStatus.Pending, listOf(camera), emptyList())
        assertEquals(SpaceChangeReaction.NotReady("Suspended"), SystemAppPickerReducer.onSpaceUsability(ready, SpaceUsability.Suspended))
        assertEquals(SpaceChangeReaction.None, SystemAppPickerReducer.onSpaceUsability(ready, SpaceUsability.Usable))
        // A commit in flight or a finished page is never disturbed.
        val submitting = SystemAppPickerReducer.submitting(ready)
        assertEquals(SpaceChangeReaction.None, SystemAppPickerReducer.onSpaceUsability(submitting, SpaceUsability.Suspended))
    }

    @Test fun togglesOnlyWhileReady() {
        val ready = SystemAppPickerReducer.loaded(SystemAppPickerUiState(), SelectionStatus.Pending, listOf(camera, mms),
            listOf(PreinstalledCandidate("com.miui.gallery", "相册")))
        assertTrue("com.android.camera" in ready.checked)
        assertTrue(ready.preinstalledChecked.isEmpty())        // Preinstalls start unchecked.
        val toggled = SystemAppPickerReducer.toggle(SystemAppPickerReducer.toggle(ready, "com.android.camera"), "com.miui.gallery")
        assertFalse("com.android.camera" in toggled.checked)
        assertEquals(setOf("com.miui.gallery"), toggled.preinstalledChecked)
        val submitting = SystemAppPickerReducer.submitting(ready)
        assertEquals(submitting, SystemAppPickerReducer.toggle(submitting, "com.android.mms"))
    }

    @Test fun groupsExcludeCriticalPackagesAndSplitPreinstalls() {
        val main = listOf(
            MainLauncherApp("com.android.settings", "设置", ApplicationInfo.FLAG_SYSTEM, "/system/priv-app/Settings/Settings.apk", null, true),
            MainLauncherApp("com.android.camera", "相机", ApplicationInfo.FLAG_SYSTEM, "/product/priv-app/MiuiCamera/MiuiCamera.apk", null, true),
            MainLauncherApp("com.miui.gallery", "相册", 0, "/data/app/MIUIGallery/base.apk", null, installedInDual = false),
            MainLauncherApp("com.android.calendar", "日历", 0, "/data/app/MIUICalendar/base.apk", null, installedInDual = true),
            MainLauncherApp("com.android.providers.downloads.ui", "下载管理", 0, "/data/app/DownloadProviderUi/base.apk", null, false),
            MainLauncherApp("mark.via", "Via", 0, "/data/app/~~a/mark.via-b/base.apk", null, installedInDual = false),
            MainLauncherApp("com.yzddmr6.prismspace", "PrismSpace", 0, "/data/app/~~c/com.yzddmr6.prismspace-d/base.apk", null, false),
        )
        val entries = listOf(
            SystemAppSelectionEntry("com.android.settings", null, SystemAppTarget.Available, critical = true, inDefault = false,
                installed = true, hasLauncherEntry = true),
            SystemAppSelectionEntry("com.android.camera", null, SystemAppTarget.Unavailable, critical = false, inDefault = true,
                installed = true, hasLauncherEntry = true),
            // Critical, though HyperOS ships it as a /data/app preinstall: never offered in either group.
            SystemAppSelectionEntry("com.android.providers.downloads.ui", null, SystemAppTarget.Available, critical = true,
                inDefault = false, installed = false, hasLauncherEntry = false),
        )
        val (system, preinstalled) = pickerGroups(main, entries, selfPackage = "com.yzddmr6.prismspace")
        assertEquals(listOf("com.android.camera"), system.map { it.pkg })
        assertTrue(system.single().inDefault)
        assertEquals(listOf("com.miui.gallery"), preinstalled.map { it.pkg })   // Calendar is already in the dual space.
    }
}
