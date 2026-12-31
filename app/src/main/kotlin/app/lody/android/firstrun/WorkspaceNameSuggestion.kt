package app.lody.android.firstrun

import java.util.Locale

/**
 * A first workspace name from the signed-in account: the company in a work address, or the
 * person's first name when the address says nothing about one. An account without a name goes by the
 * mailbox instead. Kept in step with iOS `WorkspaceNameSuggestion`.
 */
internal object WorkspaceNameSuggestion {
    /** Relay addresses: neither side of the address says anything about the person. */
    private val relayDomains = setOf("appleid", "github")

    private val personalDomains = setOf(
        "gmail", "googlemail", "outlook", "hotmail", "live", "msn", "icloud", "me", "mac", "yahoo", "ymail", "aol",
        "proton", "protonmail", "pm", "gmx", "mail", "yandex", "hey", "fastmail", "zoho", "naver", "daum", "hanmail",
        "qq", "163", "126", "yeah", "sina", "foxmail", "aliyun",
    ) + relayDomains

    /** Second-level labels of registries such as `co.uk`; the name sits before them. */
    private val registryLabels = setOf("co", "com", "net", "org", "ac", "edu", "gov", "ne", "or", "go")

    fun make(email: String, name: String, defaultName: String, ownedName: (String) -> String): String =
        company(email) ?: (firstName(name) ?: mailboxName(email))?.let(ownedName) ?: defaultName

    /** The label that names the domain's owner, such as `acme` in `mail.acme.co.uk`. */
    private fun domainLabel(email: String): String? {
        val sides = email.split('@').filter { it.isNotEmpty() }
        if (sides.size != 2) return null
        var labels = sides[1].lowercase(Locale.ROOT).split('.').filter { it.isNotEmpty() }
        if (labels.size < 2) return null
        labels = labels.dropLast(1)
        if (labels.size > 1 && labels.last() in registryLabels) labels = labels.dropLast(1)
        return labels.last()
    }

    private fun company(email: String): String? {
        val label = domainLabel(email) ?: return null
        if (label in personalDomains || label.startsWith("xn--")) return null
        return label.split('-').filter { it.isNotEmpty() }
            .joinToString(" ") { part -> part.replaceFirstChar { it.uppercase(Locale.ROOT) } }
            .ifEmpty { null }
    }

    /** An account without a name reports its address instead. */
    private fun firstName(name: String): String? =
        name.takeUnless { '@' in it }?.split(Regex("\\s+"))?.firstOrNull { it.isNotEmpty() }

    private fun mailboxName(email: String): String? {
        if ('@' !in email || domainLabel(email) in relayDomains) return null
        return email.substringBefore('@').substringBefore('+').split(Regex("\\P{L}+"))
            .firstOrNull { it.length >= 2 }?.replaceFirstChar { it.uppercase(Locale.ROOT) }
    }
}
