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
    if (lines.size < 3 || lines[0].trimEnd(' ', '\t') != "---") {
        return FrontmatterResult(found = false, body = text)
    }

    val closeIndex = (1 until lines.size).firstOrNull { lines[it].trimEnd(' ', '\t') == "---" }
        ?: return FrontmatterResult(found = false, body = text)

    val blockLines = lines.subList(1, closeIndex)
    if (!looksLikeYamlFrontmatter(blockLines)) {
        return FrontmatterResult(found = false, body = text)
    }

    val body = lines.subList(closeIndex + 1, lines.size).joinToString("\n").trim()
    val fields = mutableMapOf<String, MutableList<String>>()
    var currentKey = ""
    for (line in blockLines) {
        currentKey = parseYamlFieldLine(line, currentKey, fields)
    }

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

private fun looksLikeYamlFrontmatter(lines: List<String>): Boolean {
    var hasKey = false
    for (line in lines) {
        when (classifyFrontmatterLine(line, hasKey)) {
            FrontmatterLineKind.INVALID -> return false
            FrontmatterLineKind.KEY_VALUE -> hasKey = true
            FrontmatterLineKind.OTHER_VALID -> Unit
        }
    }
    return hasKey
}

private enum class FrontmatterLineKind {
    INVALID,
    KEY_VALUE,
    OTHER_VALID
}

private fun classifyFrontmatterLine(line: String, hasKey: Boolean): FrontmatterLineKind {
    val trimmed = line.trim()
    val isListItem = trimmed.startsWith("- ") || trimmed == "-"
    val isIndented = line.startsWith(' ') || line.startsWith('\t')
    val keyValue = splitYamlKeyValue(line)

    return when {
        trimmed.isEmpty() || trimmed.startsWith('#') -> FrontmatterLineKind.OTHER_VALID
        isListItem -> if (hasKey) FrontmatterLineKind.OTHER_VALID else FrontmatterLineKind.INVALID
        keyValue != null && keyValue.first.isNotEmpty() -> FrontmatterLineKind.KEY_VALUE
        hasKey && isIndented -> FrontmatterLineKind.OTHER_VALID
        else -> FrontmatterLineKind.INVALID
    }
}

private fun parseYamlFieldLine(
    line: String,
    currentKey: String,
    fields: MutableMap<String, MutableList<String>>
): String {
    val trimmed = line.trim()
    if (trimmed.isEmpty() || trimmed.startsWith('#')) return currentKey
    if (trimmed.startsWith("- ") && currentKey.isNotEmpty()) {
        addYamlItem(fields, currentKey, trimmed.removePrefix("- ").trim())
        return currentKey
    }
    val keyValue = splitYamlKeyValue(line) ?: return currentKey
    val key = keyValue.first.lowercase()
    val value = keyValue.second
    if (value.isNotEmpty()) {
        val items = if (value.startsWith('[') && value.endsWith(']')) {
            value.substring(1, value.length - 1).trim()
                .takeIf { it.isNotEmpty() }
                ?.split(',')
                ?.map { it.trim() }
                .orEmpty()
        } else {
            listOf(value)
        }
        items.forEach { addYamlItem(fields, key, it) }
    }
    return key
}

private fun addYamlItem(fields: MutableMap<String, MutableList<String>>, key: String, rawValue: String) {
    val item = unquoteYaml(rawValue)
    if (item.isNotEmpty()) {
        fields.getOrPut(key) { mutableListOf() } += item
    }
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
    return when {
        value.length >= 2 && value.first() == '"' && value.last() == '"' ->
            unescapeDoubleQuoted(value.substring(1, value.length - 1))
        value.length >= 2 && value.first() == '\'' && value.last() == '\'' ->
            value.substring(1, value.length - 1).replace("''", "'").trim()
        else -> value
    }
}

private fun unescapeDoubleQuoted(inner: String): String {
    val out = StringBuilder(inner.length)
    var index = 0
    while (index < inner.length) {
        val next = if (inner[index] == '\\' && index + 1 < inner.length) inner[index + 1] else null
        if (next == '"' || next == '\\') {
            out.append(next)
            index += 2
        } else {
            out.append(inner[index])
            index++
        }
    }
    return out.toString().trim()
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
