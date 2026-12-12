package com.athathin.musicdeck.updates

/**
 * Turns a release's notes (a CHANGELOG.md section: headings such as "New:" or "Changed and fixed:" with "- " items under
 * them) into the rows of the release notes dialog: each item is an "Update" or a "Bug fix". The same rules as the PC apps.
 */
object ReleaseNotes {
    enum class Kind { Update, BugFix }

    /** One line of the notes. [text] may hold **bold** parts; links are already plain text. */
    data class Item(val kind: Kind, val text: String)

    private val bullet = Regex("[-*•]\\s+(.*)")
    private val link = Regex("\\[([^\\]]+)\\]\\([^)]*\\)")
    private val spaces = Regex("\\s+")

    fun parse(notes: String?): List<Item> {
        val items = mutableListOf<Item>()
        if (notes.isNullOrBlank()) return items
        var kind = Kind.Update
        var current: StringBuilder? = null
        var currentIsBullet = false

        fun flush() {
            val c = current ?: return
            val text = clean(c.toString())
            if (text.isNotEmpty()) items += Item(kind, text)
            current = null
        }

        for (raw in notes.replace("\r\n", "\n").split('\n')) {
            val line = raw.trimEnd()
            val trimmed = line.trimStart()
            if (trimmed.isEmpty()) { flush(); continue }

            val b = bullet.matchEntire(trimmed)
            if (b != null) {
                flush()
                current = StringBuilder(b.groupValues[1])
                currentIsBullet = true
                continue
            }
            // a heading: "## Fixed", or a line of its own that ends with ':' ("Changed and fixed:")
            val heading = trimmed.startsWith('#') ||
                (trimmed.endsWith(':') && (current == null || !currentIsBullet || !line[0].isWhitespace()))
            if (heading) { flush(); kind = kindOf(trimmed); continue }

            // more of the item above (an indented next line), or a plain sentence of its own
            val c = current
            if (c != null && (!currentIsBullet || line[0].isWhitespace())) { c.append(' ').append(trimmed); continue }
            flush()
            current = StringBuilder(trimmed)
            currentIsBullet = false
        }
        flush()
        return items
    }

    /** A heading that speaks of fixes starts the "Bug fix" items; any other starts "Update" ones. */
    fun kindOf(heading: String) =
        if (heading.contains("fix", ignoreCase = true) || heading.contains("bug", ignoreCase = true)) Kind.BugFix else Kind.Update

    /** [text](link) becomes text, `code` loses its marks, and runs of spaces become one. */
    fun clean(text: String) = spaces.replace(link.replace(text, "$1").replace("`", ""), " ").trim()

    /** Splits "a **b** c" into ("a ", false), ("b", true), (" c", false); a "**" left open isn't bold. */
    fun runs(text: String): List<Pair<String, Boolean>> {
        val parts = text.split("**")
        val lastBold = parts.size - (if (parts.size % 2 == 0) 1 else 0)
        return parts.mapIndexedNotNull { i, p -> if (p.isEmpty()) null else p to (i % 2 == 1 && i < lastBold) }
    }
}
