package com.eddyizm.tempus.util

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Drift: list settings keep working in every language: the values are code, only the titles are translated. */
class TranslatedArraysTest {

    private val res = File("src/main/res")
    private val base = arrays(File(res, "values/arrays.xml"))
    private val languages = res.listFiles { d -> d.name.startsWith("values-") && File(d, "arrays.xml").isFile }!!
        .associate { it.name to arrays(File(it, "arrays.xml")) }

    private fun elements(file: File, tag: String): List<Element> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    private fun arrays(file: File): Map<String, List<String>> = elements(file, "string-array").associate { a ->
        val items = a.getElementsByTagName("item")
        a.getAttribute("name") to (0 until items.length).map { items.item(it).textContent }
    }

    /** The titles and values arrays of each list setting. */
    private val lists = elements(File(res, "xml/global_preferences.xml"), "ListPreference").mapNotNull { p ->
        fun array(name: String) = listOf("app:$name", "android:$name").map { p.getAttribute(it) }.firstOrNull { it.isNotEmpty() }
            ?.removePrefix("@array/")
        array("entries")?.let { entries -> entries to array("entryValues")!! }
    }.distinct()

    @Test
    fun valuesAreNotTranslated() {
        assertTrue(lists.isNotEmpty() && languages.isNotEmpty())
        val wrong = languages.flatMap { (language, arrays) ->
            lists.mapNotNull { (_, values) ->
                val unknown = arrays[values].orEmpty() - base.getValue(values).toSet()
                if (unknown.isEmpty()) null else "$language/$values: $unknown"
            }
        }
        assertTrue(wrong.toString(), wrong.isEmpty())
    }

    @Test
    fun everyValueHasATitle() {
        val wrong = languages.flatMap { (language, arrays) ->
            lists.mapNotNull { (titles, values) ->
                val have = (arrays[titles] ?: base.getValue(titles)).size
                // the Android Auto tabs have more values than titles in every language
                val need = minOf((arrays[values] ?: base.getValue(values)).size, base.getValue(titles).size)
                if (have >= need) null else "$language/$titles: $have of $need"
            }
        }
        assertTrue(wrong.toString(), wrong.isEmpty())
    }
}
