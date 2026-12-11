package app.lody.android.e2ee

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class DataExtractionRulesTest {
    private fun locateAppMainFile(relativePath: String): File {
        val candidates = listOf(
            File("app/src/main/$relativePath"),
            File("src/main/$relativePath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
    }

    @Test
    fun manifestBindsDataExtractionRulesAndDisablesAllowBackup() {
        val manifest = locateAppMainFile("AndroidManifest.xml")
        val text = manifest.readText()
        assertTrue(
            "AndroidManifest.xml must disable allowBackup",
            text.contains("""android:allowBackup="false""""),
        )
        assertTrue(
            "AndroidManifest.xml must bind android:dataExtractionRules",
            text.contains("""android:dataExtractionRules="@xml/data_extraction_rules""""),
        )
    }

    @Test
    fun dataExtractionRulesExcludeCloudBackupAndDeviceTransfer() {
        val xmlFile = locateAppMainFile("res/xml/data_extraction_rules.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile)
        doc.documentElement.normalize()
        assertTrue(doc.documentElement.tagName == "data-extraction-rules")

        for (section in listOf("cloud-backup", "device-transfer")) {
            val nodes = doc.getElementsByTagName(section)
            assertTrue("Missing <$section> element", nodes.length == 1)
            val sectionEl = nodes.item(0) as org.w3c.dom.Element
            val excludes = sectionEl.getElementsByTagName("exclude")
            val domains = (0 until excludes.length).map { i ->
                val el = excludes.item(i) as org.w3c.dom.Element
                el.getAttribute("domain") to el.getAttribute("path")
            }.toSet()
            for (required in listOf("root", "file", "database", "sharedpref", "external")) {
                assertTrue(
                    "<$section> must exclude domain=$required path=.",
                    (required to ".") in domains,
                )
            }
        }
    }
}
