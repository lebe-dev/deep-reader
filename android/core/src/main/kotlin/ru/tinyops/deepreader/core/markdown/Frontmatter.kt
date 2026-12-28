package ru.tinyops.deepreader.core.markdown

/**
 * Metadata extracted from a leading YAML frontmatter block (`---` ... `---`)
 * in a Markdown document, alongside the body text with that block removed.
 */
data class FrontmatterResult(
    val found: Boolean,
    val body: String,
    val title: String = "",
    val author: String = "",
    val sourceUrl: String = ""
)

/**
 * Extracts a leading YAML frontmatter block from [text] and returns the
 * stripped body plus recognized metadata fields (`title`, `author`,
 * `source`/`url`).
 *
 * The parser is intentionally conservative: if the block does not open and
 * close with a `---` fence on its own line, or does not look like YAML
 * key-value pairs, [FrontmatterResult.found] is false and [FrontmatterResult.body]
 * is the original [text].
 */
fun parseFrontmatter(text: String): FrontmatterResult {
    val normalized = text.replace("\r\n", "\n")
    val lines = normalized.split('\n')
    if (lines.size < 3 || !isFrontmatterFence(lines[0])) {
        return FrontmatterResult(found = false, body = text)
    }

    val closeIndex = (1 until lines.size).firstOrNull { isFrontmatterFence(lines[it]) }
        ?: return FrontmatterResult(found = false, body = text)

    val blockLines = lines.subList(1, closeIndex)
    if (!looksLikeYamlFrontmatter(blockLines)) {
        return FrontmatterResult(found = false, body = text)
    }

    val body = lines.subList(closeIndex + 1, lines.size).joinToString("\n").trim()
    val fields = parseYamlFields(blockLines)

    val title = fields["title"].orEmpty().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    val author = fields["author"].orEmpty()
        .map { stripWikilink(it) }
        .filter { it.isNotEmpty() }
        .joinToString(", ")
    val sourceUrl = listOf("source", "url")
        .asSequence()
        .flatMap { fields[it].orEmpty().asSequence() }
        .map { it.trim() }
        .firstOrNull { isHttpUrl(it) }
        .orEmpty()

    return FrontmatterResult(
        found = true,
        body = body,
        title = title,
        author = author,
        sourceUrl = sourceUrl
    )
}

private fun isFrontmatterFence(line: String): Boolean = line.trimEnd(' ', '\t') == "---"

private fun looksLikeYamlFrontmatter(lines: List<String>): Boolean {
    var hasKey = false
    for (line in lines) {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith('#')) continue
        if (trimmed.startsWith("- ") || trimmed == "-") {
            if (!hasKey) return false
            continue
        }
        val keyValue = splitYamlKeyValue(line)
        if (keyValue != null && keyValue.first.isNotEmpty()) {
            hasKey = true
            continue
        }
        if (hasKey && (line.startsWith(' ') || line.startsWith('\t'))) {
            continue
        }
        return false
    }
    return hasKey
}

private fun parseYamlFields(lines: List<String>): Map<String, MutableList<String>> {
    val fields = mutableMapOf<String, MutableList<String>>()
    var currentKey = ""

    for (line in lines) {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.startsWith('#')) continue
        if (trimmed.startsWith("- ") && currentKey.isNotEmpty()) {
            val item = unquoteYaml(trimmed.removePrefix("- ").trim())
            if (item.isNotEmpty()) fields.getOrPut(currentKey) { mutableListOf() } += item
            continue
        }
        val keyValue = splitYamlKeyValue(line) ?: continue
        currentKey = keyValue.first.lowercase()
        val value = keyValue.second
        if (value.isEmpty()) continue
        if (value.startsWith('[') && value.endsWith(']')) {
            val inner = value.substring(1, value.length - 1).trim()
            if (inner.isNotEmpty()) {
                for (part in inner.split(',')) {
                    val item = unquoteYaml(part.trim())
                    if (item.isNotEmpty()) fields.getOrPut(currentKey) { mutableListOf() } += item
                }
            }
            continue
        }
        val item = unquoteYaml(value)
        if (item.isNotEmpty()) fields.getOrPut(currentKey) { mutableListOf() } += item
    }
    return fields
}

private fun splitYamlKeyValue(line: String): Pair<String, String>? {
    if (line.startsWith(' ') || line.startsWith('\t')) return null
    val colon = line.indexOf(':')
    if (colon <= 0) return null
    val key = line.substring(0, colon).trim()
    if (key.isEmpty() || key.any { it == ' ' || it == '\t' }) return null
    val rest = line.substring(colon + 1)
    if (rest.isNotEmpty() && rest[0] != ' ' && rest[0] != '\t') return null
    return key to rest.trim()
}

private fun unquoteYaml(raw: String): String {
    val value = raw.trim()
    if (value.length >= 2 && value.first() == '"' && value.last() == '"') {
        val inner = value.substring(1, value.length - 1)
        val out = StringBuilder(inner.length)
        var index = 0
        while (index < inner.length) {
            if (inner[index] == '\\' && index + 1 < inner.length) {
                val next = inner[index + 1]
                if (next == '"' || next == '\\') {
                    out.append(next)
                    index += 2
                    continue
                }
            }
            out.append(inner[index])
            index++
        }
        return out.toString().trim()
    }
    if (value.length >= 2 && value.first() == '\'' && value.last() == '\'') {
        return value.substring(1, value.length - 1).replace("''", "'").trim()
    }
    return value
}

private fun stripWikilink(raw: String): String {
    val value = raw.trim()
    if (value.startsWith("[[") && value.endsWith("]]")) {
        val inner = value.substring(2, value.length - 2).trim()
        val bar = inner.indexOf('|')
        return if (bar >= 0) inner.substring(bar + 1).trim() else inner
    }
    return value
}

private fun isHttpUrl(raw: String): Boolean {
    val lower = raw.lowercase()
    val afterScheme = when {
        lower.startsWith("http://") -> raw.substring("http://".length)
        lower.startsWith("https://") -> raw.substring("https://".length)
        else -> return false
    }
    val hostEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#')).let { if (it < 0) afterScheme.length else it }
    val host = afterScheme.substring(0, hostEnd)
    return host.isNotEmpty() && host.none { it.isWhitespace() }
}
