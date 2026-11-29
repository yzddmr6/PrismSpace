package com.yzddmr6.prismspace.util

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** The string resources of the app modules, read from the resource files (never from source code). */
internal object StringResourceFiles {
    val MODULES = listOf("mobile", "shared", "engine", "assembly", "watcher")
    val LOCALES = listOf("values", "values-zh", "values-zh-rTW")

    /** A string resource directory of [module] for [locale] (e.g. `values-zh`); null when absent. */
    fun dir(module: String, locale: String): File? = file("$module/src/main/res/$locale").takeIf(File::isDirectory)

    /** Every XML file of one resource directory, by file name. */
    fun files(module: String, locale: String): List<File> =
        dir(module, locale)?.listFiles().orEmpty().filter { it.isFile && it.extension == "xml" }.sortedBy { it.name }

    /** The translatable `<string>` entries of [resourceFile]: name → text. */
    fun strings(resourceFile: File): Map<String, String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(resourceFile).documentElement
        return (0 until root.childNodes.length).mapNotNull { index ->
            val element = root.childNodes.item(index) as? Element ?: return@mapNotNull null
            if (element.tagName != "string" || element.getAttribute("translatable") == "false") return@mapNotNull null
            element.getAttribute("name") to element.textContent
        }.toMap()
    }

    /** All translatable strings of one module and locale: name → text. */
    fun strings(module: String, locale: String): Map<String, String> =
        files(module, locale).fold(emptyMap()) { acc, file -> acc + strings(file) }

    fun file(path: String): File {
        val fromRoot = File(path)
        if (fromRoot.exists()) return fromRoot
        return File("..", path)
    }
}
