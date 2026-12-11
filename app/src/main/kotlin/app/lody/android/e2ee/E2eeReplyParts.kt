package app.lody.android.e2ee

/** Splits a host reply into bridge-sized parts without ever cutting a character in two. */
internal object E2eeReplyParts {
    const val PART_CHARS = 60_000

    fun split(text: String, size: Int = PART_CHARS): List<String> {
        require(size >= 2)
        if (text.length <= size) return listOf(text)
        val parts = ArrayList<String>(text.length / size + 1)
        var start = 0
        while (start < text.length) {
            var end = minOf(start + size, text.length)
            if (end < text.length && Character.isHighSurrogate(text[end - 1])) end -= 1
            parts.add(text.substring(start, end))
            start = end
        }
        return parts
    }
}
