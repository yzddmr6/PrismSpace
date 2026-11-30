package com.yzddmr6.prismspace.prism.verify

import com.yzddmr6.prismspace.util.StringResourceFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * foreground-conduct guard (design "护栏"): every call in the shipped modules' main sources that can put
 * something in front of the user — `startActivity*`, `startMainActivity`, `requestPermissions`,
 * `requestQuietMode*`, and an activity-result launcher (`rememberLauncherForActivityResult` /
 * `registerForActivityResult`) — is registered here with how it is triggered. A new call site fails
 * until someone says which. A site that runs in an automatic context (state classification, a broadcast
 * receiver, a service, the Application, a timer) may only be a [Trigger.NoUiTrampoline].
 *
 * A site is named `<module>:<path under com/yzddmr6/prismspace>#<enclosing function>`; several calls in
 * one function share one entry.
 */
class ForegroundEntryRegistryTest {

    enum class Trigger {
        /** The user just tapped the control (or a notification action) this call serves. */
        UserTap,
        /** The direct continuation of a flow the user is in (setup result, install confirmation). */
        FlowContinuation,
        /** Shows nothing, finishes at once, the user stays where they were. */
        NoUiTrampoline,
    }

    /**
     * [automatic]: the call can run without a user action (classification, receiver, service, provider, timer).
     * [afterWait]: a flow continuation that runs after an asynchronous wait; it must go through `whenResumed`
     * (design D7) — at once only while its screen is resumed, otherwise when that screen is next resumed.
     */
    data class Entry(val trigger: Trigger, val automatic: Boolean, val why: String, val afterWait: Boolean = false)

    private fun tap(why: String) = Entry(Trigger.UserTap, automatic = false, why)
    private fun flow(why: String, afterWait: Boolean) = Entry(Trigger.FlowContinuation, automatic = false, why, afterWait)
    private fun trampoline(automatic: Boolean, why: String) = Entry(Trigger.NoUiTrampoline, automatic, why)

    private val registry: Map<String, Entry> = mapOf(
        // ── Shuttle grant handshake: translucent carrier activities, both finish at once.
        "shared:shuttle/ShuttleCarrierActivity.kt#sendToParentProfileQuietlyIfPossible" to trampoline(true,
            "carrier self-start; also run by provisioning (service) and the provider's onCreate"),
        "shared:shuttle/ShuttleCarrierActivity.kt#onCreate" to trampoline(true, "the carrier's cross-profile hop to the parent carrier"),
        // ── The connection (design D1/D2) and the convergence trampoline (D3).
        "mobile:prism/launch/AndroidAppOpenPorts.kt#sendLaunchRelay" to trampoline(true,
            "the forwarded relay request: an open tapped by the user, or the connect step (also the automatic, in-front-only one)"),
        "mobile:prism/service/ProfileEntryLauncher.kt#startConvergence" to trampoline(false,
            "Theme.NoDisplay trampoline: privileged creation the user started, or continue-setup tapped"),
        "mobile:prism/service/ProfileEntryLauncher.kt#start" to tap(
            "the dual-space entry page: unlock, continue setup, and reconnect's second route — all tapped; never automatic"),
        // ── Opening apps and pages the user tapped.
        "shared:engine/PrismManager.kt#launchApp" to tap("open a clone"),
        "mobile:prism/launch/LaunchRelay.kt#start" to tap("the relay starts the clone whose open the user tapped (one-time nonce)"),
        "mobile:shortcut/PrismAppShortcut.kt#launch" to tap("a launcher shortcut tapped"),
        "mobile:LauncherActivity.java#onCreate" to tap("the launcher icon, forwarded to the main UI"),
        "mobile:MainActivity.java#onCreateInProfile" to tap("the main UI opened inside the dual space"),
        "mobile:prism/compose/nav/ShellEntry.kt#startShell" to tap("share sheet / shortcut / failure action bringing the shell up"),
        "mobile:prism/compose/vm/AppEntries.kt#openShizukuEntry" to tap("open Shizuku"),
        "mobile:prism/compose/vm/DiagnosticsExporter.kt#launchShare" to tap("export diagnostics"),
        "mobile:prism/compose/vm/SettingsViewModel.kt#runProbe" to tap("open PrismProbe"),
        "mobile:prism/failure/FailureActions.kt#openWebPage" to tap("a link"),
        "mobile:prism/failure/FailureActions.kt#openSystemSettingsScreen" to tap("a failure card's or row's settings action"),
        "mobile:prism/failure/FailureActions.kt#openUnknownSourcesSettings" to tap("allow unknown sources"),
        "mobile:prism/service/InstallSourcePermissionHelper.kt#openUnknownSourceSettings" to tap("allow unknown sources"),
        "mobile:prism/service/ProfileDownloadsLauncher.kt#open" to tap("open the dual-space install entry"),
        "mobile:prism/ui/ProfileDownloadsActivity.kt#openProfileEntryForForegroundInstall" to tap("install entry opened from a file manager"),
        "mobile:prism/transfer/TransferOpenCoordinator.kt#forward" to tap("open a transferred file"),
        "mobile:prism/transfer/TransferOpener.kt#start" to tap("open a transferred file"),
        "mobile:setup/SetupFlow.kt#open" to tap("create space"),
        "shared:bridge/CoreBridgeOperations.kt#openAppDetails" to tap("a bridge command sent by a tap in the other space"),
        "engine:AdbShell.kt#launchIntent" to tap("developer tool run from adb shell"),
        // Helpers without callers today: whoever calls them must be a tap.
        "shared:util/Activities.java#startActivity" to tap("helper"),
        "shared:util/Apps.java#showInMarket" to tap("helper"),
        "shared:util/Apps.java#launch" to tap("helper"),
        "shared:util/GooglePlayStore.java#showApp" to tap("helper"),
        "shared:util/SettingsUtils.kt#launchActivity" to tap("helper"),
        // ── Permission requests and system pickers: only by the control that names them.
        "mobile:prism/compose/component/NotificationStatusRow.kt#NotificationStatusRow" to tap("「通知未开启 · 开启」 row"),
        "mobile:prism/compose/screen/FilesScreen.kt#FilesScreen" to tap("send files: system picker"),
        "mobile:settings/profile/PrismProfileEntryScreen.kt#PrismProfileEntryScreen" to tap("send files: system picker"),
        // ── Space resume and pause.
        "mobile:prism/compose/space/SpaceActivation.kt#activateProfile" to tap("resume tapped"),
        "shared:util/Users.kt#requestQuietModeDisabled" to tap("resume tapped; the system shows its confirmation"),
        "watcher:watcher/PrismWatcher.kt#onStartCommand" to tap("the watcher notification's pause / lock action"),
        "watcher:watcher/PrismWatcher.kt#requestQuietModeApi29" to tap("the watcher notification's pause action"),
        "watcher:watcher/PrismWatcher.kt#requestQuietMode" to tap("the watcher notification's pause action"),
        "watcher:watcher/PrismWatcher.kt#startSystemSyncSettings" to tap("the watcher notification's pause action, system fallback"),
        "engine:home/DummyHomeActivity.kt#onResume" to flow("hands back to the real home during a tapped pause/resume", afterWait = false),
        // ── Flow continuations.
        "mobile:MainActivity.java#startSetupWizard" to flow("the app opened with no space, after the initial state wait", afterWait = true),
        "mobile:setup/SetupActivity.kt#onCreate" to flow("registers the system provisioning flow the user starts", afterWait = false),
        "mobile:setup/compose/SetupController.kt#finishSuccessfulProvisioning" to flow("back to the shell after the provisioning wait", afterWait = true),
        "mobile:prism/compose/vm/ProvisioningFeedback.kt#showCreateSuccess" to flow("back to the shell after privileged creation", afterWait = true),
        "mobile:prism/compose/vm/ProvisioningFeedback.kt#showCreatePending" to flow("back to the shell after privileged creation", afterWait = true),
        "mobile:settings/profile/ProfileApkInstaller.kt#confirm" to flow("the installer confirmation once the session is written", afterWait = true),
    )

    @Test fun everyForegroundCallSiteIsRegistered() {
        val found = scan()
        assertTrue("the scan found the sites it is meant to guard", "mobile:prism/service/ProfileEntryLauncher.kt#start" in found)
        val missing = found.keys - registry.keys
        assertEquals("foreground entries with no registered trigger:\n" +
            missing.joinToString("\n") { "$it  ← ${found.getValue(it)}" }, emptySet<String>(), missing)
        val stale = registry.keys - found.keys
        assertEquals("registered sites that no longer exist", emptySet<String>(), stale)
    }

    @Test fun automaticSitesAreNoUiTrampolinesOnly() {
        val wrong = registry.filterValues { it.automatic && it.trigger != Trigger.NoUiTrampoline }
        assertEquals("automatic contexts may only use a no-UI trampoline", emptyMap<String, Entry>(), wrong)
        registry.forEach { (site, entry) -> assertTrue("$site says why", entry.why.isNotBlank()) }
    }

    /**
     * The stated exception to D7: a failure whose tap had no surface of its own (a launcher shortcut that
     * could not open its clone) brings the main UI forward to show the failure card. It stays as it is.
     */
    private val afterWaitExceptions = mapOf(
        "mobile:prism/failure/FailureCenter.kt#bringShellToFront" to
            "shortcut-open failure: the tap had no screen of its own; the shell is brought up to carry the failure card",
    )

    @Test fun continuationsAfterAWaitGoThroughWhenResumed() {
        val bodies = scanBodies()
        val afterWait = registry.filterValues { it.afterWait }
        assertTrue("the after-wait column is used", afterWait.isNotEmpty())
        afterWait.forEach { (site, entry) ->
            assertEquals("$site: only flow continuations carry the after-wait mark", Trigger.FlowContinuation, entry.trigger)
            assertTrue("$site follows a wait, so it must act through whenResumed", bodies.getValue(site).contains("whenResumed("))
        }
        registry.filterValues { it.trigger == Trigger.FlowContinuation && !it.afterWait }.keys.forEach { site ->
            assertTrue("$site is registered as not following a wait", site in bodies)
        }
        afterWaitExceptions.forEach { (function, why) ->
            assertTrue("$function exception states its reason", why.isNotBlank())
            val (module, rest) = function.split(":", limit = 2)
            val (path, name) = rest.split("#", limit = 2)
            val text = StringResourceFiles.file("$module/src/main/java/com/yzddmr6/prismspace/$path").readText()
            assertTrue("$function still exists and still brings the shell forward", Regex("""fun\s+$name\b[^\n]*startShell\(""").containsMatchIn(text))
        }
    }

    @Test fun theStateClassificationPathStartsNothingButTheNoUiStep() {
        // The automatic path (classification → auto recovery → connect) has no call site of its own.
        val automatic = listOf("SpaceStateRepository.kt", "SpaceBridgeAutoRecovery.kt", "SpaceConnect.kt")
        val sites = scan().keys.filter { site -> automatic.any { site.contains("/$it#") } }
        assertEquals(emptyList<String>(), sites)
    }

    // ── The scan ──────────────────────────────────────────────────────────

    private val modules = listOf("shared", "engine", "mobile", "watcher")
    private val call = Regex("""\b(startActivity\w*|startMainActivity|requestPermissions|requestQuietMode\w*|rememberLauncherForActivityResult|registerForActivityResult)\s*\(""")
    private val kotlinFun = Regex("""\bfun\s+(?:<[^>]+>\s*)?(?:[\w.]+\.)?(\w+)\s*\(""")
    private val javaMethod = Regex("""^\s*(?:@\w+(?:\([^)]*\))?\s+)*(?:(?:public|protected|private|static|final|synchronized|abstract)\s+)*[\w<>\[\],.?]+\s+(\w+)\s*\([^;]*$""")
    private val notMethods = setOf("if", "for", "while", "switch", "catch", "return", "new", "else", "try", "synchronized")

    /** site → first matching line. */
    private fun scan(): Map<String, String> = scanSites().mapValues { it.value.first }

    /** site → the source from its enclosing declaration down to the call (where `whenResumed(` must appear). */
    private fun scanBodies(): Map<String, String> = scanSites().mapValues { it.value.second }

    private fun scanSites(): Map<String, Pair<String, String>> = buildMap {
        modules.forEach { module ->
            val base = StringResourceFiles.file("$module/src/main/java/com/yzddmr6/prismspace")
            base.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.sorted().forEach { file ->
                val lines = file.readLines()
                lines.forEachIndexed { index, line ->
                    call.findAll(line).forEach { match ->
                        val trimmed = line.trimStart()
                        val name = match.groupValues[1]
                        val isComment = line.substring(0, match.range.first).contains("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")
                        val isDeclaration = Regex("""\bfun\s+(?:[\w.]+\.)?$name\s*\(""").containsMatchIn(line) ||
                            Regex("""\b(void|boolean)\s+$name\s*\(""").containsMatchIn(line)
                        if (!isComment && !isDeclaration) {
                            val (name, from) = enclosing(lines, index, match.range.first, file.extension == "java") ?: (null to index)
                            val site = "$module:${file.relativeTo(base).invariantSeparatorsPath}#$name"
                            val body = lines.subList(from, index + 1).joinToString("\n")
                            putIfAbsent(site, "${index + 1}: ${line.trim().take(100)}" to body)
                        }
                    }
                }
            }
        }
    }

    /** The nearest declaration above [column] of line [index] whose body still encloses it (brace depth). */
    private fun enclosing(lines: List<String>, index: Int, column: Int, java: Boolean): Pair<String, Int>? {
        var depth = 0
        for (j in index downTo 0) {
            val text = if (j == index) lines[j].substring(0, column) else lines[j]
            depth += text.count { it == '{' } - text.count { it == '}' }
            val declared = kotlinFun.find(text)?.groupValues?.get(1)
                ?: if (java && j != index) javaMethod.find(text)?.groupValues?.get(1)?.takeIf { it !in notMethods } else null
            // An expression body (`fun f() = start…(`, possibly continued on the next lines) encloses without a brace.
            if (declared != null && (depth > 0 || (depth == 0 && text.contains("=")))) return declared to j
        }
        return null
    }
}
