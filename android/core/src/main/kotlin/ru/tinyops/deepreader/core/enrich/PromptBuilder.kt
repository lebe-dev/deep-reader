package ru.tinyops.deepreader.core.enrich

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import ru.tinyops.deepreader.core.model.CefrLevel
import ru.tinyops.deepreader.core.model.LookupKind
import ru.tinyops.deepreader.core.model.PhraseType
import ru.tinyops.deepreader.core.model.Settings
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.TranslateRequest
import ru.tinyops.deepreader.core.model.TranslateResponse
import ru.tinyops.deepreader.core.pipeline.PipelineDefaults

/** A rendered system and user message pair for one completion. */
data class Prompt(val system: String, val user: String)

/**
 * Builds the system and user messages for every pipeline completion.
 *
 * Prompt templates come from the reader's settings and fall back to
 * [PipelineDefaults]. Placeholders are substituted per request, and the
 * known-word instruction reaches the model whatever template is in force.
 */
object PromptBuilder {
    private const val KNOWN_WORDS_PLACEHOLDER = "{{known_words}}"
    private const val KNOWN_WORDS_MARKER = "The reader already knows the following words"

    private val PLACEHOLDERS =
        Regex("\\{\\{(enrichment_version|known_words|target_language|cefr_level|min_difficulty)}}")

    private val CEFR_LEVELS = listOf(
        CefrLevel.A2,
        CefrLevel.B1,
        CefrLevel.B2,
        CefrLevel.C1,
        CefrLevel.C2
    )

    private val PHRASE_TYPES = listOf(
        PhraseType.IDIOM,
        PhraseType.PHRASAL_VERB,
        PhraseType.TERM
    )

    /**
     * Strict JSON Schema of an enrichment completion, used when the provider
     * supports `response_format` with a schema.
     */
    val enrichmentSchema: JsonObject = schemaOf(
        """
        {
          "type": "object",
          "required": ["difficult_words", "phrases", "sentences", "glossary"],
          "additionalProperties": false,
          "properties": {
            "difficult_words": {
              "type": "array",
              "items": {
                "type": "object",
                "required": ["token_index", "lemma", "translation", "cefr_level"],
                "additionalProperties": false,
                "properties": {
                  "token_index": {"type": "integer"},
                  "lemma":       {"type": "string"},
                  "translation": {"type": "string"},
                  "cefr_level":  {"type": "string", "enum": ["A2","B1","B2","C1","C2"]}
                }
              }
            },
            "phrases": {
              "type": "array",
              "items": {
                "type": "object",
                "required": ["start_index", "end_index", "type", "text", "translation"],
                "additionalProperties": false,
                "properties": {
                  "start_index": {"type": "integer"},
                  "end_index":   {"type": "integer"},
                  "type":        {"type": "string", "enum": ["idiom","phrasal_verb","term"]},
                  "text":        {"type": "string"},
                  "translation": {"type": "string"}
                }
              }
            },
            "sentences": {
              "type": "array",
              "items": {
                "type": "object",
                "required": ["start_index", "end_index", "translation"],
                "additionalProperties": false,
                "properties": {
                  "start_index": {"type": "integer"},
                  "end_index":   {"type": "integer"},
                  "translation": {"type": "string"}
                }
              }
            },
            "glossary": {
              "type": "array",
              "items": {
                "type": "object",
                "required": ["term", "definition"],
                "additionalProperties": false,
                "properties": {
                  "term":       {"type": "string"},
                  "definition": {"type": "string"}
                }
              }
            }
          }
        }
        """
    )

    /** Strict JSON Schema of a summary completion: one abstract string. */
    val summarySchema: JsonObject = schemaOf(
        """
        {
          "type": "object",
          "required": ["summary"],
          "additionalProperties": false,
          "properties": {
            "summary": {"type": "string"}
          }
        }
        """
    )

    /** Strict JSON Schema of a single-term translation completion. */
    val translateSchema: JsonObject = schemaOf(
        """
        {
          "type": "object",
          "required": ["translation"],
          "additionalProperties": false,
          "properties": {
            "translation": {"type": "string"},
            "cefr_level": {"type": "string"},
            "phrase_type": {"type": "string"}
          }
        }
        """
    )

    /**
     * Substitutes the supported placeholders in one pass, so a replacement value
     * is never re-rendered.
     */
    fun renderPrompt(
        template: String,
        settings: Settings,
        enrichmentVersion: Int = 0,
        knownTerms: List<String> = emptyList()
    ): String = PLACEHOLDERS.replace(template) { match ->
        when (match.groupValues[1]) {
            "enrichment_version" -> enrichmentVersion.toString()
            "known_words" -> knownTerms.joinToString(", ")
            "target_language" -> settings.targetLanguage
            "cefr_level" -> settings.cefrLevel
            else -> settings.minDifficultyToHighlight
        }
    }

    /** Renders the enrichment system prompt for the given settings and terms. */
    fun enrichmentSystemPrompt(settings: Settings, enrichmentVersion: Int, knownTerms: List<String>): String {
        val template = settings.enrichmentPrompt.ifEmpty { PipelineDefaults.DEFAULT_ENRICHMENT_PROMPT }
        return appendKnownTerms(
            renderPrompt(template, settings, enrichmentVersion, knownTerms),
            template,
            knownTerms
        )
    }

    /** Builds the messages for a whole-article enrichment call. */
    fun buildEnrichPrompt(
        title: String,
        summary: String,
        tokens: List<Token>,
        settings: Settings,
        enrichmentVersion: Int = PipelineDefaults.ENRICHMENT_VERSION,
        knownTerms: List<String> = emptyList()
    ): Prompt = Prompt(
        system = enrichmentSystemPrompt(settings, enrichmentVersion, knownTerms),
        user = buildUserPrompt(title, summary, tokens)
    )

    /**
     * Builds the messages for a span-restricted enrichment call. Only the tokens
     * inside [spans] are sent, with their original indices, so the completion
     * stays small for a long article.
     */
    fun buildEnrichSpansPrompt(
        title: String,
        summary: String,
        articleTokens: List<Token>,
        spans: List<TokenSpan>,
        settings: Settings,
        enrichmentVersion: Int = PipelineDefaults.ENRICHMENT_VERSION,
        knownTerms: List<String> = emptyList()
    ): Prompt {
        val ranges = spans.joinToString(", ") { "[${it.startIndex}-${it.endIndex}]" }
        val system = enrichmentSystemPrompt(settings, enrichmentVersion, knownTerms) +
            "\nSPAN MODE: you are given ONLY a slice of the article's tokens. Their token_index " +
            "values are the original indices from the full article, so they may not start at zero " +
            "or be contiguous. Annotate ONLY the tokens within these inclusive token-index ranges: " +
            ranges + ". Emit difficult_words only when token_index falls inside one of these ranges; " +
            "emit phrases and sentences only when their entire [start_index, end_index] lies inside a " +
            "single range. Do NOT emit anything for tokens outside these ranges. Within the ranges you " +
            "MUST still translate every sentence. Keep using the original token_index values from the " +
            "input array.\n"
        val spanTokens = if (spans.isEmpty()) {
            articleTokens
        } else {
            articleTokens.filter { token -> spans.any { token.index in it } }
        }
        val user = buildUserPrompt(title, summary, spanTokens) +
            "\n\nAnnotate only these inclusive token-index ranges: " + ranges + "."
        return Prompt(system, user)
    }

    /** Builds the messages for the summary step. */
    fun buildSummaryPrompt(title: String, originalText: String, settings: Settings): Prompt {
        val template = settings.summaryPrompt.ifEmpty { PipelineDefaults.DEFAULT_SUMMARY_PROMPT }
        return Prompt(
            system = renderPrompt(template, settings),
            user = "Article title: $title\n\nArticle text:\n$originalText"
        )
    }

    /** Builds the messages for the content-normalization step. */
    fun buildNormalizePrompt(title: String, text: String, settings: Settings): Prompt = Prompt(
        system = renderNormalizePrompt(settings.normalizePrompt, settings.targetLanguage),
        user = "Article title: $title\n\nArticle text:\n$text"
    )

    /**
     * Builds the messages for a single-term translation. The user message names
     * the kind so the model knows which optional facet is being asked for.
     */
    fun buildTranslatePrompt(request: TranslateRequest, settings: Settings): Prompt {
        val template = settings.translatePrompt.ifEmpty { PipelineDefaults.DEFAULT_TRANSLATE_PROMPT }
        val kind = if (request.kind == LookupKind.PHRASE) "Phrase" else "Word"
        val user = StringBuilder("$kind: ${request.text}")
        if (request.lemma.isNotEmpty() && !request.lemma.equals(request.text, ignoreCase = true)) {
            user.append("\nDictionary form: ").append(request.lemma)
        }
        if (request.context.isNotEmpty()) {
            user.append("\nSentence: ").append(request.context)
        }
        return Prompt(renderPrompt(template, settings), user.toString())
    }

    /**
     * Filters one translation answer. Returns null when the model produced no
     * translation; an invented CEFR level or phrase type, and a facet that does
     * not belong to the requested kind, are dropped.
     */
    fun sanitizeTranslation(raw: TranslateResponse, kind: String): TranslateResponse? {
        val translation = raw.translation.trim()
        if (translation.isEmpty()) return null
        return if (kind == LookupKind.PHRASE) {
            TranslateResponse(
                translation = translation,
                cefrLevel = null,
                phraseType = raw.phraseType?.takeIf { it in PHRASE_TYPES }
            )
        } else {
            TranslateResponse(
                translation = translation,
                cefrLevel = raw.cefrLevel?.takeIf { it in CEFR_LEVELS },
                phraseType = null
            )
        }
    }

    private fun appendKnownTerms(rendered: String, template: String, knownTerms: List<String>): String {
        if (knownTerms.isEmpty()) return dropPlaceholderLine(rendered)
        if (template.contains(KNOWN_WORDS_PLACEHOLDER)) return rendered
        return rendered + "\n" + PipelineDefaults.KNOWN_WORDS_INSTRUCTION
            .replace(KNOWN_WORDS_PLACEHOLDER, knownTerms.joinToString(", "))
    }

    private fun dropPlaceholderLine(rendered: String): String {
        if (!rendered.contains(KNOWN_WORDS_MARKER)) return rendered
        return rendered.split('\n')
            .filterNot { it.contains(KNOWN_WORDS_MARKER) }
            .joinToString("\n")
    }
}

private fun buildUserPrompt(title: String, summary: String, tokens: List<Token>): String {
    val tokenJson = buildJsonArray {
        for (token in tokens) {
            add(
                buildJsonObject {
                    put("index", token.index)
                    put("text", token.text)
                }
            )
        }
    }
    val summaryBlock = if (summary.isBlank()) {
        ""
    } else {
        "Article summary (for context only, do not annotate it):\n$summary\n\n"
    }
    return "Article title: $title\n\n" + summaryBlock +
        "Tokenized text (index → text):\n$tokenJson\n\nReturn the enrichment JSON as specified."
}

private fun schemaOf(json: String): JsonObject = Json.parseToJsonElement(json.trimIndent()).jsonObject
