package com.yzddmr6.prismspace.prism.failure

import com.yzddmr6.prismspace.failure.Attribution
import com.yzddmr6.prismspace.failure.Failure
import com.yzddmr6.prismspace.failure.FailureAction
import com.yzddmr6.prismspace.failure.FailureReason
import com.yzddmr6.prismspace.prism.compose.vm.testZhResolver
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class FailurePresenterTest {

    private fun present(reason: FailureReason, subject: String? = null, action: FailureAction? = null) =
        presentFailure(Failure(reason, "op", detail = "java.lang.IllegalStateException: secret detail | at x.y(Z.kt:1)"), subject, action, testZhResolver)

    @Test fun codeIsShownOnlyForAppDefectAndPlatformLimit() {
        FailureReason.entries.forEach { reason ->
            val shown = present(reason)
            val expectsCode = reason.attribution == Attribution.AppDefect || reason.attribution == Attribution.PlatformLimit
            if (expectsCode) assertEquals(reason.code, shown.code) else assertNull("${reason.code} must not show a code", shown.code)
        }
    }

    @Test fun detailNeverReachesThePresentation() {
        FailureReason.entries.forEach { reason ->
            val shown = present(reason, subject = "微博")
            listOf(shown.title, shown.body, shown.attributionLabel, shown.actionLabel.orEmpty()).forEach {
                assertFalse("${reason.code}: $it", it.contains("IllegalStateException") || it.contains("secret detail"))
            }
        }
    }

    @Test fun unexpectedServedFailureMatchesTheSpecScenario() {
        val shown = present(FailureReason.Unexpected)
        assertEquals("PrismSpace 的问题", shown.attributionLabel)
        assertEquals("导出诊断信息", shown.actionLabel)
        assertEquals("unexpected", shown.code)
        assertEquals("代码：unexpected", shown.codeLine(testZhResolver))
    }

    @Test fun launchDeniedNamesTheAppAndNeverTheMode() {
        val shown = present(FailureReason.LaunchDeniedBySystem, subject = "微博")
        assertTrue(shown.body.contains("系统拒绝了打开 微博 的请求"))
        assertFalse(shown.body.contains("权限模式"))
        assertEquals("系统限制", shown.attributionLabel)
    }

    @Test fun slotOccupiedBlamesTheOccupantNotADeviceLimit() {
        val shown = present(FailureReason.WorkProfileSlotOccupied)
        assertTrue(shown.body.contains("占用了名额"))
        assertFalse(shown.body.contains("仅允许一个双开空间"))
        assertEquals("需要在系统或其它应用中操作", shown.attributionLabel)
        assertEquals("打开系统设置", shown.actionLabel)
    }

    @Test fun installerConfirmUnavailableIsThirdPartyInterference() {
        val shown = present(FailureReason.InstallerConfirmUnavailable)
        assertTrue(shown.body.contains("无法打开系统安装确认页"))
        assertEquals("受其它应用影响", shown.attributionLabel)
    }

    @Test fun pausedSpaceOffersResumeEverywhere() {
        val shown = present(FailureReason.SpacePaused)
        assertEquals("需要你操作", shown.attributionLabel)
        assertEquals(FailureAction.ResumeSpace, shown.action)
        assertEquals("恢复双开空间", shown.actionLabel)
    }

    @Test fun callerMayOverrideTheNextStepButNotTheDescription() {
        val shown = present(FailureReason.SpaceDisconnected, action = FailureAction.None)
        assertEquals(FailureAction.None, shown.action)
        assertNull(shown.actionLabel)
        assertEquals(present(FailureReason.SpaceDisconnected).body, shown.body)
    }

    @Test fun missingSubjectFallsBackToAGenericWord() {
        assertTrue(present(FailureReason.AppMissing).body.contains("这个分身"))
        assertTrue(present(FailureReason.SourceUnreadable).body.contains("这个文件"))
    }

    @Test fun everyReasonHasTitleAndBodyInAllThreeLocalesWithIdenticalKeys() {
        val locales = listOf("values", "values-zh", "values-zh-rTW").associateWith { failStrings(it) }
        val reference = locales.getValue("values-zh").keys
        locales.forEach { (dir, strings) -> assertEquals("fail_* keys of $dir", reference, strings.keys) }
        FailureReason.entries.forEach { reason ->
            locales.forEach { (dir, strings) ->
                assertFalse("$dir missing title of ${reason.code}", strings["fail_${reason.code}_title"].isNullOrBlank())
                assertFalse("$dir missing body of ${reason.code}", strings["fail_${reason.code}_body"].isNullOrBlank())
            }
        }
    }

    @Test fun noFailureStringCarriesInternalJargon() {
        val banned = listOf(
            Regex("Exception"), Regex("Shuttle", RegexOption.IGNORE_CASE), Regex("\\bbridge\\b", RegexOption.IGNORE_CASE),
            Regex("桥接"), Regex("profile owner", RegexOption.IGNORE_CASE), Regex("安静模式"), Regex("安靜模式"),
            Regex("工作资料事实"), Regex("跨资料"), Regex("跨資料"), Regex("quiet mode", RegexOption.IGNORE_CASE),
        )
        listOf("values", "values-zh", "values-zh-rTW").forEach { dir ->
            failStrings(dir).forEach { (name, value) ->
                banned.forEach { word -> assertFalse("$dir/$name contains ${word.pattern}", word.containsMatchIn(value)) }
            }
        }
    }

    @Test fun queueKeepsAtMostThreeAndDropsTheOldest() {
        var queue = emptyList<PendingFailure>()
        (1L..4L).forEach { queue = enqueueFailure(queue, PendingFailure(it, Failure(FailureReason.Unexpected, "op$it"))) }
        assertEquals(listOf(2L, 3L, 4L), queue.map { it.id })
        assertNotNull(queue.firstOrNull())
    }

    private fun failStrings(dir: String): Map<String, String> {
        val file = listOf(File("mobile/src/main/res/$dir/strings_fail.xml"), File("src/main/res/$dir/strings_fail.xml")).first(File::isFile)
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
        return (0 until root.childNodes.length).mapNotNull { i ->
            val e = root.childNodes.item(i) as? Element ?: return@mapNotNull null
            if (e.tagName != "string") null else e.getAttribute("name") to e.textContent
        }.toMap()
    }
}
