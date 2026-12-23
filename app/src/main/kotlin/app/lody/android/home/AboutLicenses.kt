package app.lody.android.home

import android.content.Context
import app.lody.android.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

internal data class LicenseEntry(
    val id: String,
    val name: String,
    val version: String? = null,
    val license: String,
    val url: String? = null,
    val assetPath: String,
    val firstParty: Boolean = false,
)

internal data class LicenseSection(
    val key: String,
    val isFirstParty: Boolean,
    val entries: List<LicenseEntry>,
)

/**
 * Loads bundled open-source notices packaged in APK assets:
 * - First-party / upstream runtime attribution (`runtime/licenses/CloudRuntime-LICENSE.txt`)
 * - Bundled appearance assets (`licenses/appearance/...`)
 * - Vendored cloud-runtime third-party notices (`runtime/licenses/...`)
 * - Generated runtime npm dependency closure (`runtime/licenses/dependencies.json`)
 */
internal object AboutLicenses {
    internal const val DEPENDENCIES_INDEX_PATH = "runtime/licenses/dependencies.json"

    private val staticEntries: List<LicenseEntry> = listOf(
        LicenseEntry(
            id = "firstparty:lody-cloud-runtime",
            name = "Lody Cloud Runtime (Innei/lody-ios)",
            license = "AGPL-3.0-only",
            url = "https://github.com/LodyAI/lody-ios",
            assetPath = "runtime/licenses/CloudRuntime-LICENSE.txt",
            firstParty = true,
        ),
        LicenseEntry(
            id = "appearance:cupertino-icons",
            name = "Cupertino Icons",
            license = "MIT",
            url = "https://github.com/flutter/cupertino_icons",
            assetPath = "licenses/appearance/CupertinoIcons-MIT.txt",
        ),
        LicenseEntry(
            id = "appearance:inter",
            name = "Inter",
            license = "OFL-1.1",
            url = "https://github.com/rsms/inter",
            assetPath = "licenses/appearance/Inter-OFL.txt",
        ),
        LicenseEntry(
            id = "appearance:jetbrains-mono",
            name = "JetBrains Mono",
            license = "OFL-1.1",
            url = "https://github.com/JetBrains/JetBrainsMono",
            assetPath = "licenses/appearance/JetBrainsMono-OFL.txt",
        ),
        LicenseEntry(
            id = "appearance:lucide",
            name = "Lucide",
            license = "ISC",
            url = "https://github.com/lucide-icons/lucide",
            assetPath = "licenses/appearance/Lucide-LICENSE.txt",
        ),
        LicenseEntry(
            id = "vendor:acp-extension-dsh",
            name = "acp-extension-dsh",
            license = "Apache-2.0",
            url = "https://github.com/LodyAI/acp-extension-dsh",
            assetPath = "runtime/licenses/acp-extension-dsh-LICENSE.txt",
        ),
        LicenseEntry(
            id = "vendor:@loro-dev/roost",
            name = "@loro-dev/roost",
            version = "0.5.0",
            license = "MIT",
            url = "https://github.com/loro-dev/roost",
            assetPath = "runtime/licenses/loro-dev-roost-0.5.0-LICENSE.txt",
        ),
        LicenseEntry(
            id = "vendor:@noble/curves",
            name = "@noble/curves",
            version = "2.4.0",
            license = "MIT",
            url = "https://github.com/paulmillr/noble-curves",
            assetPath = "runtime/licenses/noble-curves-2.4.0-LICENSE.txt",
        ),
        LicenseEntry(
            id = "vendor:@noble/hashes",
            name = "@noble/hashes",
            version = "2.4.0",
            license = "MIT",
            url = "https://github.com/paulmillr/noble-hashes",
            assetPath = "runtime/licenses/noble-hashes-2.4.0-LICENSE.txt",
        ),
    )

    @Volatile
    /** Built catalog, keyed by the localized unknown-license label it was built with. */
    private var cachedCatalog: Pair<String, List<LicenseEntry>>? = null

    suspend fun loadCatalog(context: Context): List<LicenseEntry> {
        val unknownLicense = context.getString(R.string.about_license_unknown)
        cachedCatalog?.takeIf { it.first == unknownLicense }?.let { return it.second }
        return withContext(Dispatchers.IO) {
            cachedCatalog?.takeIf { it.first == unknownLicense }?.let { return@withContext it.second }
            val assets = context.assets
            val readAsset: (String) -> String? = { path ->
                runCatching { assets.open(path).bufferedReader().use { it.readText() } }.getOrNull()
            }
            val built = buildCatalog(readAsset(DEPENDENCIES_INDEX_PATH), unknownLicense, readAsset)
            cachedCatalog = unknownLicense to built
            built
        }
    }

    suspend fun loadText(context: Context, entry: LicenseEntry): String? = withContext(Dispatchers.IO) {
        runCatching {
            context.assets.open(entry.assetPath).bufferedReader().use { it.readText().trim() }
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }

    internal fun buildCatalog(
        dependenciesJson: String?,
        unknownLicense: String,
        readAsset: (String) -> String?,
    ): List<LicenseEntry> {
        val raw = mutableListOf<LicenseEntry>()
        for (entry in staticEntries) {
            if (readAsset(entry.assetPath) != null) raw += entry
        }
        val array = dependenciesJson?.let { runCatching { JSONArray(it) }.getOrNull() }
        if (array != null) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val name = obj.optString("name").trim()
                val version = obj.optString("version").trim()
                if (name.isEmpty() || version.isEmpty()) continue
                val assetPath = "runtime/licenses/${name.replace('/', '-')}-$version-LICENSE.txt"
                val text = readAsset(assetPath) ?: continue
                raw += LicenseEntry(
                    id = "npm:$name@$version",
                    name = name,
                    version = version,
                    license = detectSpdx(text, unknownLicense),
                    assetPath = assetPath,
                )
            }
        }
        val unique = LinkedHashMap<String, LicenseEntry>()
        val sortedRaw = raw.sortedWith(
            compareBy<LicenseEntry>({ !it.firstParty }, { it.name.lowercase() }, { it.version.orEmpty() }),
        )
        for (entry in sortedRaw) {
            val key = "${entry.name}@${entry.version.orEmpty()}"
            if (key !in unique) unique[key] = entry
        }
        val merged = unique.values.toList()
        val nameCounts = merged.groupingBy { it.name }.eachCount()
        return merged.map { entry ->
            if ((nameCounts[entry.name] ?: 0) > 1 && !entry.version.isNullOrEmpty()) {
                entry.copy(name = "${entry.name}@${entry.version}")
            } else {
                entry
            }
        }
    }

    internal fun filterAndGroup(entries: List<LicenseEntry>, query: String): List<LicenseSection> {
        val needle = query.trim()
        val filtered = if (needle.isEmpty()) {
            entries
        } else {
            entries.filter { entry ->
                entry.name.contains(needle, ignoreCase = true) ||
                    entry.license.contains(needle, ignoreCase = true)
            }
        }
        val sections = mutableListOf<LicenseSection>()
        val own = filtered.filter { it.firstParty }
        if (own.isNotEmpty()) {
            sections += LicenseSection(key = "app", isFirstParty = true, entries = own)
        }
        val thirdParty = filtered.filterNot { it.firstParty }
        val grouped = thirdParty.groupBy { leadingLetter(it.name) }
        val keys = grouped.keys.sortedWith(Comparator { left, right ->
            when {
                left == right -> 0
                left == "#" -> 1
                right == "#" -> -1
                else -> left.compareTo(right)
            }
        })
        for (letter in keys) {
            val items = grouped[letter].orEmpty().sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            if (items.isNotEmpty()) {
                sections += LicenseSection(key = letter, isFirstParty = false, entries = items)
            }
        }
        return sections
    }

    internal fun leadingLetter(name: String): String {
        val bare = if (name.startsWith("@") && '/' in name) name.substringAfter('/') else name
        val first = bare.firstOrNull()?.uppercaseChar()
        return if (first != null && first in 'A'..'Z') first.toString() else "#"
    }

    internal fun detectSpdx(text: String, unknownLicense: String): String {
        val head = text.take(1500)
        return when {
            head.contains("GNU AFFERO GENERAL PUBLIC LICENSE", ignoreCase = true) -> "AGPL-3.0-only"
            head.contains("Apache License", ignoreCase = true) && head.contains("2.0") -> "Apache-2.0"
            head.contains("SIL OPEN FONT LICENSE", ignoreCase = true) -> "OFL-1.1"
            head.contains("ISC License", ignoreCase = true) -> "ISC"
            head.contains("Mozilla Public License", ignoreCase = true) && head.contains("2.0") -> "MPL-2.0"
            head.contains("Zero-Clause BSD", ignoreCase = true) -> "0BSD"
            head.contains("MIT License", ignoreCase = true) ||
                head.contains("Permission is hereby granted, free of charge", ignoreCase = true) -> "MIT"
            head.contains("Redistribution and use in source and binary forms", ignoreCase = true) -> {
                if (head.contains("neither the name", ignoreCase = true) ||
                    head.contains("names of its contributors", ignoreCase = true)
                ) "BSD-3-Clause" else "BSD-2-Clause"
            }
            head.contains("GNU LESSER GENERAL PUBLIC LICENSE", ignoreCase = true) -> "LGPL"
            head.contains("GNU GENERAL PUBLIC LICENSE", ignoreCase = true) -> "GPL"
            head.contains("unlicense.org", ignoreCase = true) -> "Unlicense"
            else -> unknownLicense
        }
    }
}
