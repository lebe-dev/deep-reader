package ru.tinyops.deepreader.core.model

/**
 * Legal wire values for enum-like fields.
 *
 * They stay strings rather than Kotlin enums so a value introduced by a newer
 * server does not fail deserialization.
 */
object ArticleStatus {
    const val QUEUED = "queued"
    const val FETCHING = "fetching"
    const val FETCHED = "fetched"
    const val ENRICHING = "enriching"
    const val ENRICHED = "enriched"
    const val FETCH_FAILED = "fetch_failed"
    const val ENRICH_FAILED = "enrich_failed"
    const val TOPUP_QUEUED = "topup_queued"
    const val BLOCKED = "blocked"
}

object ReEnrichMode {
    const val FULL = "full"
    const val TOPUP = "topup"
}

object CefrLevel {
    const val A2 = "A2"
    const val B1 = "B1"
    const val B2 = "B2"
    const val C1 = "C1"
    const val C2 = "C2"
}

object PhraseType {
    const val IDIOM = "idiom"
    const val PHRASAL_VERB = "phrasal_verb"
    const val TERM = "term"
}

object ContentFormat {
    const val PLAIN = "plain"
    const val MARKDOWN = "markdown"
}

object SourceType {
    const val ARTICLE = "article"
    const val COMMENTS = "comments"
    const val AUDIO = "audio"
}

object FontSize {
    const val S = "s"
    const val M = "m"
    const val L = "l"
    const val XL = "xl"
}

object LineHeight {
    const val COMPACT = "compact"
    const val NORMAL = "normal"
    const val RELAXED = "relaxed"
}

object LookupKind {
    const val WORD = "word"
    const val PHRASE = "phrase"
}

object LookupSource {
    const val TAP = "tap"
    const val MANUAL = "manual"
}

object TranslationSource {
    const val GLOSSARY = "glossary"
    const val VOCAB = "vocab"
}

/** Seeded settings values. */
object SettingsDefaults {
    const val CEFR_LEVEL = CefrLevel.B2
    const val TARGET_LANGUAGE = "ru"
    const val MIN_DIFFICULTY = CefrLevel.B2
    const val FONT_SIZE = FontSize.M
    const val LINE_HEIGHT = LineHeight.NORMAL
    const val MARKDOWN_WARN_THRESHOLD = 5
    const val PUBLIC_PAGE_TTL_HOURS = 72

    /** The settings snapshot used before the first sync and without a server. */
    fun defaultSettings(): Settings = Settings(
        cefrLevel = CEFR_LEVEL,
        targetLanguage = TARGET_LANGUAGE,
        llmModel = "",
        minDifficultyToHighlight = MIN_DIFFICULTY,
        markdownWarnThreshold = MARKDOWN_WARN_THRESHOLD,
        enrichmentPrompt = "",
        summaryPrompt = "",
        normalizePrompt = "",
        translatePrompt = "",
        chatPrompt = "",
        botWallSignatures = "",
        chunkTokens = 0,
        fontSize = FONT_SIZE,
        lineHeight = LINE_HEIGHT,
        vocabAssist = true,
        skipSummary = false,
        publicPageTtlHours = 0,
        updatedAt = ""
    )
}

/** Accepted bounds for settings values. */
object SettingsLimits {
    const val MAX_MARKDOWN_WARN_THRESHOLD = 100
    const val MAX_ENRICHMENT_PROMPT_LEN = 8000
    const val MAX_BOT_WALL_SIGNATURES_LEN = 4000
    const val MIN_CHUNK_TOKENS = 50
    const val MAX_CHUNK_TOKENS = 2000
}

/** Accepted bounds for public pages. */
object PublishLimits {
    const val MIN_TTL_HOURS = 1
    const val MAX_TTL_HOURS = 8760
    const val MAX_TITLE_LEN = 300
    const val MAX_DESCRIPTION_LEN = 1000
}

/** Accepted bounds for vocabulary, translation, and reading-state requests. */
object RequestLimits {
    const val MAX_COLLAPSED_BRANCHES = 5000
    const val MAX_SURFACE_FORMS = 10
    const val MAX_LOOKUP_BATCH = 200
    const val MAX_TRANSLATE_TEXT_LEN = 200
    const val MAX_TRANSLATE_CONTEXT_LEN = 500
    const val MAX_PASSKEY_NAME_LEN = 64
    const val MAX_CHAT_QUESTION_LEN = 2000
    const val MAX_CHAT_QUOTE_LEN = 2000
    const val MAX_CHAT_MESSAGE_CONTENT_LEN = 32000
    const val MAX_STORED_CHAT_MESSAGES = 100
    const val MAX_CHAT_HISTORY_MESSAGES = 20
    const val MAX_CHAT_ARTICLE_CONTEXT_BYTES = 120000
}
