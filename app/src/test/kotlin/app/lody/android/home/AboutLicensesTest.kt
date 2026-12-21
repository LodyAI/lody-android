package app.lody.android.home

import org.junit.Assert.*
import org.junit.Test

class AboutLicensesTest {
    @Test
    fun buildsCatalogFromStaticAndRuntimeDependenciesWithDeduplicationAndSpdxDetection() {
        val assets = mapOf(
            "runtime/licenses/CloudRuntime-LICENSE.txt" to "GNU AFFERO GENERAL PUBLIC LICENSE\nVersion 3",
            "licenses/appearance/Inter-OFL.txt" to "SIL OPEN FONT LICENSE Version 1.1",
            "licenses/appearance/Lucide-LICENSE.txt" to "ISC License\nCopyright",
            "runtime/licenses/loro-crdt-1.19.1-LICENSE.txt" to "MIT License\nPermission is hereby granted, free of charge",
            "runtime/licenses/foo-1.0.0-LICENSE.txt" to "Apache License\nVersion 2.0, January 2004",
            "runtime/licenses/foo-2.0.0-LICENSE.txt" to "BSD\nRedistribution and use in source and binary forms\nneither the name of the copyright holder",
        )
        val depsJson = """
            [
              {"name": "loro-crdt", "version": "1.19.1"},
              {"name": "loro-crdt", "version": "1.19.1"},
              {"name": "foo", "version": "1.0.0"},
              {"name": "foo", "version": "2.0.0"},
              {"name": "missing-pkg", "version": "0.1.0"}
            ]
        """.trimIndent()

        val catalog = AboutLicenses.buildCatalog(depsJson, "Open Source License") { assets[it] }

        assertEquals(6, catalog.size)
        assertTrue(catalog.first().firstParty)
        assertEquals("AGPL-3.0-only", catalog.first().license)
        assertEquals("MIT", catalog.first { it.name == "loro-crdt" }.license)
        assertEquals("Apache-2.0", catalog.first { it.name == "foo@1.0.0" }.license)
        assertEquals("BSD-3-Clause", catalog.first { it.name == "foo@2.0.0" }.license)
        assertTrue(catalog.none { it.name == "missing-pkg" })
    }

    @Test
    fun groupsFirstPartyThenAlphabeticalWithScopedPackagesAndHashLast() {
        val entries = listOf(
            LicenseEntry("1", "Lody Cloud Runtime", null, "AGPL-3.0-only", null, "a", firstParty = true),
            LicenseEntry("2", "@loro-dev/roost", "0.4.0", "MIT", null, "b"),
            LicenseEntry("3", "99-util", "1.0.0", "ISC", null, "c"),
            LicenseEntry("4", "Inter", null, "OFL-1.1", null, "d"),
        )

        val sections = AboutLicenses.filterAndGroup(entries, "")
        assertEquals(listOf("app", "I", "R", "#"), sections.map { it.key })
        assertTrue(sections[0].isFirstParty)
        assertEquals(listOf("@loro-dev/roost"), sections[2].entries.map { it.name })
        assertEquals(listOf("99-util"), sections[3].entries.map { it.name })

        val filtered = AboutLicenses.filterAndGroup(entries, "ofl")
        assertEquals(listOf("I"), filtered.map { it.key })
        assertEquals(listOf("Inter"), filtered[0].entries.map { it.name })
    }
}
