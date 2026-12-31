package app.lody.android.firstrun

import java.util.Locale

/**
 * A first workspace name from the signed-in account: the company in a work address, or the
 * person's first name when the address says nothing about one. Kept in step with iOS
 * `WorkspaceNameSuggestion`.
 */
internal object WorkspaceNameSuggestion {
    private val personalDomains = setOf(
        "gmail", "googlemail", "outlook", "hotmail", "live", "msn", "icloud", "me", "mac", "yahoo", "ymail", "aol",
        "proton", "protonmail", "pm", "gmx", "mail", "yandex", "hey", "fastmail", "zoho", "naver", "daum", "hanmail",
        "qq", "163", "126", "yeah", "sina", "foxmail", "aliyun",
        // Relay addresses: the domain belongs to the provider, not the person's company.
        "appleid", "github",
    )

    /** Second-level labels of registries such as `co.uk`; the name sits before them. */
    private val registryLabels = setOf("co", "com", "net", "org", "ac", "edu", "gov", "ne", "or", "go")

    fun make(email: String, name: String, defaultName: String, ownedName: (String) -> String): String =
        company(email) ?: firstName(name)?.let(ownedName) ?: defaultName

    private fun company(email: String): String? {
        val sides = email.split('@').filter { it.isNotEmpty() }
        if (sides.size != 2) return null
        var labels = sides[1].lowercase(Locale.ROOT).split('.').filter { it.isNotEmpty() }
        if (labels.size < 2) return null
        labels = labels.dropLast(1)
        if (labels.size > 1 && labels.last() in registryLabels) labels = labels.dropLast(1)
        val label = labels.last()
        if (label in personalDomains || label.startsWith("xn--")) return null
        return label.split('-').filter { it.isNotEmpty() }
            .joinToString(" ") { part -> part.replaceFirstChar { it.uppercase(Locale.ROOT) } }
            .ifEmpty { null }
    }

    /** An account without a name reports its address instead. */
    private fun firstName(name: String): String? =
        name.takeUnless { '@' in it }?.split(Regex("\\s+"))?.firstOrNull { it.isNotEmpty() }
}
