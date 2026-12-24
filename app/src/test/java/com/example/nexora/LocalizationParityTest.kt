package com.example.nexora

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class LocalizationParityTest {

    private fun parseKeys(file: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        val map = mutableMapOf<String, String>()
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val name = node.attributes.getNamedItem("name").nodeValue
            map[name] = node.textContent.trim()
        }
        return map
    }

    @Test
    fun `english and burmese string resources have exact key parity and non-blank values`() {
        val enFile = File("src/main/res/values/strings.xml")
        val myFile = File("src/main/res/values-my/strings.xml")
        assertTrue("Missing English strings.xml at ${enFile.absolutePath}", enFile.exists())
        assertTrue("Missing Burmese strings.xml at ${myFile.absolutePath}", myFile.exists())

        val en = parseKeys(enFile)
        val my = parseKeys(myFile)

        val missingInMy = en.keys - my.keys
        val missingInEn = my.keys - en.keys
        assertEquals("Keys missing in Burmese (values-my): $missingInMy", emptySet<String>(), missingInMy)
        assertEquals("Keys missing in English (values): $missingInEn", emptySet<String>(), missingInEn)

        val blankEn = en.filterValues { it.isBlank() }.keys
        val blankMy = my.filterValues { it.isBlank() }.keys
        assertEquals("Blank English strings: $blankEn", emptySet<String>(), blankEn)
        assertEquals("Blank Burmese strings: $blankMy", emptySet<String>(), blankMy)
    }
}
