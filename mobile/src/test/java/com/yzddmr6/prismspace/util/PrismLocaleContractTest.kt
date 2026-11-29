package com.yzddmr6.prismspace.util

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class PrismLocaleContractTest {

    @Test
    fun `traditional chinese deliberately falls back to simplified chinese`() {
        assertEquals(listOf("zh-TW", "zh-CN"), PrismLocale.localeTagsFor(PrismLocale.ZH_TW))
        assertEquals(listOf("zh-CN"), PrismLocale.localeTagsFor(PrismLocale.ZH))
        assertEquals(listOf("en"), PrismLocale.localeTagsFor(PrismLocale.EN))
        assertEquals(emptyList<String>(), PrismLocale.localeTagsFor(PrismLocale.SYSTEM))
    }

    @Test
    fun `all language choices have resources and settings entries`() {
        val required = setOf(
            "prism_language_system",
            "prism_language_en",
            "prism_language_zh",
            "prism_language_zh_tw",
        )
        assertTrue(stringsIn("mobile/src/main/res/values/strings.xml").keys.containsAll(required))
        assertTrue(stringsIn("mobile/src/main/res/values-zh/strings.xml").keys.containsAll(required))
        assertTrue(stringsIn("mobile/src/main/res/values-zh-rTW/strings.xml").containsKey("prism_language_zh_tw"))

        val settingsSource = file("mobile/src/main/java/com/yzddmr6/prismspace/prism/compose/screen/SettingsScreen.kt").readText()
        listOf("SYSTEM", "EN", "ZH", "ZH_TW").forEach { choice ->
            assertTrue("Missing language choice: $choice", settingsSource.contains("PrismLocale.$choice"))
        }
    }

    @Test
    fun `the three locales translate exactly the same keys in every resource file of every module`() {
        // Simplified Chinese is the source of truth; English and Traditional Chinese carry the same
        // translatable keys, file by file (no Traditional Chinese string falls back to Simplified).
        // A file holding only translatable="false" entries (preferences, constants) is locale-free.
        StringResourceFiles.MODULES.forEach { module ->
            val byLocale = StringResourceFiles.LOCALES.associateWith { locale ->
                StringResourceFiles.files(module, locale)
                    .associate { it.name to StringResourceFiles.strings(it).keys }
                    .filterValues { it.isNotEmpty() }
            }
            val zh = byLocale.getValue("values-zh")
            if (zh.isEmpty()) return@forEach
            StringResourceFiles.LOCALES.forEach { locale ->
                assertEquals("$module/$locale has other string files than values-zh", zh.keys, byLocale.getValue(locale).keys)
                zh.forEach { (name, keys) ->
                    val other = byLocale.getValue(locale).getValue(name)
                    assertEquals("$module/$locale/$name missing keys", emptySet<String>(), keys - other)
                    assertEquals("$module/$locale/$name extra keys", emptySet<String>(), other - keys)
                }
            }
        }
    }

    @Test
    fun `every module with Simplified Chinese strings also has the other two locales`() {
        StringResourceFiles.MODULES.forEach { module ->
            if (StringResourceFiles.strings(module, "values-zh").isEmpty()) return@forEach
            StringResourceFiles.LOCALES.forEach { locale ->
                assertTrue("$module has no $locale strings", StringResourceFiles.strings(module, locale).isNotEmpty())
            }
        }
    }

    @Test
    fun `production mappers cannot restore a hard coded fallback catalog`() {
        val production = file("mobile/src/main/java")
            .walkTopDown()
            .filter { it.isFile && it.extension in setOf("kt", "java") }
            .joinToString("\n") { it.readText() }

        assertFalse(production.contains("zhFallback"))
        assertFalse(production.contains("zhTemplate"))
    }

    @Test
    fun `live resources use one product name and current space terminology`() {
        val forbiddenValues = listOf(
            Regex("Cross-land", RegexOption.IGNORE_CASE),
            Regex("\\bMainland\\b", RegexOption.IGNORE_CASE),
            Regex("棱镜空间|棱鏡空間|稜鏡空間"),
        )
        liveResourceFiles().forEach { resourceFile ->
            stringsIn(resourceFile).forEach { (name, value) ->
                forbiddenValues.forEach { forbidden ->
                    assertFalse(
                        "Forbidden term ${forbidden.pattern} in ${resourceFile.path}:$name",
                        forbidden.containsMatchIn(value),
                    )
                }
                if (name == "app_name") {
                    assertEquals("Unexpected product name in ${resourceFile.path}", "PrismSpace", value.trim())
                }
            }
        }
    }

    private fun liveResourceFiles(): Sequence<File> =
        listOf("mobile", "shared", "engine", "installer", "assembly", "probe", "open", "watcher")
            .asSequence()
            .map(::file)
            .filter(File::isDirectory)
            .flatMap { module -> module.walkTopDown().asSequence() }
            .filter { candidate ->
                candidate.isFile &&
                    candidate.extension == "xml" &&
                    candidate.invariantSeparatorsPath.contains("/src/") &&
                    candidate.invariantSeparatorsPath.contains("/res/values")
            }

    private fun stringsIn(path: String): Map<String, String> = stringsIn(file(path))

    private fun stringsIn(resourceFile: File): Map<String, String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(resourceFile).documentElement
        return (0 until root.childNodes.length).mapNotNull { index ->
            val element = root.childNodes.item(index) as? Element ?: return@mapNotNull null
            if (element.tagName != "string") return@mapNotNull null
            element.getAttribute("name") to element.textContent
        }.toMap()
    }

    private fun file(path: String): File {
        val fromRoot = File(path)
        if (fromRoot.exists()) return fromRoot
        return File("..", path)
    }
}
