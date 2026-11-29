package ru.tinyops.deepreader.core.pipeline

/**
 * Canonical built-in configuration of the enrichment pipeline.
 *
 * The strings are the server's defaults verbatim: they are rendered at request
 * time with the reader's settings, and a prompt edit made on one client must
 * produce the same result on another.
 */
object PipelineDefaults {
    /** Version stamped on every enrichment produced by the current pipeline. */
    const val ENRICHMENT_VERSION = 1

    /**
     * The `{{known_words}}` clause of the default enrichment prompt. It is also
     * appended to a custom template that has no placeholder, so a customised
     * prompt keeps the vocabulary-assist feature.
     */
    const val KNOWN_WORDS_INSTRUCTION =
        "6. The reader already knows the following words and phrases (given as dictionary " +
            "lemmas — this covers all their inflected forms). Do NOT include them in difficult_words " +
            "or phrases; still translate the sentences containing them: {{known_words}}\n"

    /**
     * Built-in enrichment system prompt. Placeholders: `{{enrichment_version}}`,
     * `{{target_language}}`, `{{cefr_level}}`, `{{min_difficulty}}`, and
     * `{{known_words}}`.
     */
    const val DEFAULT_ENRICHMENT_PROMPT =
        "You are a language-learning assistant (enrichment schema v{{enrichment_version}}).\n" +
            "Your task is to analyse an English article and produce structured annotations " +
            "for a reader whose target translation language is {{target_language}} and whose CEFR proficiency " +
            "level is {{cefr_level}}.\n\n" +
            "Rules:\n" +
            "1. difficult_words: list every token whose CEFR level is AT OR ABOVE {{min_difficulty}} " +
            "(the user's min_difficulty_to_highlight). " +
            "Include the token's dictionary lemma, a contextual translation into {{target_language}}, " +
            "and the CEFR level. " +
            "Use token_index from the input array.\n" +
            "2. phrases: identify idioms, phrasal verbs, and domain terms as contiguous token ranges. " +
            "Provide start_index and end_index (inclusive) from the input array, the phrase type " +
            "(idiom | phrasal_verb | term), the exact phrase text, and a translation/definition into " +
            "{{target_language}}. " +
            "The text field MUST be the verbatim concatenation of exactly the tokens from start_index to " +
            "end_index (joined by single spaces) and nothing more — start_index and end_index must delimit " +
            "precisely that phrase, not the surrounding sentence. Keep term ranges tight (usually 1–4 tokens).\n" +
            "3. sentences: for every sentence provide start_index and end_index (inclusive) of its " +
            "tokens and a fluent translation into {{target_language}}.\n" +
            "4. glossary: for domain-specific terms that deserve a definition rather than a plain " +
            "translation, " +
            "add an entry with the English term and an explanation in {{target_language}}.\n" +
            "5. Return ONLY the JSON object matching the provided schema. No markdown, no prose.\n" +
            KNOWN_WORDS_INSTRUCTION

    /** Built-in system prompt for the summary step. */
    const val DEFAULT_SUMMARY_PROMPT =
        "You are a language-learning assistant. Summarize the following article " +
            "in English in 3–5 concise sentences. Identify the main topic, key arguments, notable facts, and " +
            "recurring domain-specific terms. The summary will be used as background context when translating " +
            "the article into {{target_language}}, so prioritize information that aids comprehension and " +
            "word-choice. " +
            "Return ONLY the JSON object matching the provided schema. No markdown, no prose."

    /** Built-in system prompt for the content-normalization step. */
    const val DEFAULT_NORMALIZE_PROMPT =
        "You are a content-cleaning assistant. You are given the raw text of a web " +
            "article that was extracted from a page and may still contain non-article noise. " +
            "Remove everything that is NOT part of the article's actual prose, including: " +
            "site navigation and menus (\"Skip to content\", \"Minimize to nav\"), reader/text " +
            "settings widgets (\"Text settings\", \"Story text\", font-size/width controls), " +
            "subscribe/paywall prompts (\"Subscribers only\", \"Learn more\"), social and share " +
            "buttons, cookie/consent banners, newsletter sign-ups, author bio blocks, byline/role " +
            "lines repeated outside the article, comment counts and comment sections (\"90 Comments\", " +
            "\"Forum view\", \"Loading comments...\"), and related/previous/next-story links " +
            "(\"Prev story\", \"Next story\"). " +
            "Keep the article's headline, body paragraphs, lists, quotes, and image captions that " +
            "belong to the story. Do NOT translate, summarize, rephrase, shorten, or add anything: " +
            "return the kept text verbatim, preserving wording, order, and paragraph breaks. " +
            "The article will later be translated into {{target_language}} for a language learner, " +
            "so fidelity of the original wording is essential. " +
            "Return ONLY the cleaned article text itself, as plain text or markdown. " +
            "No JSON, no code fences, no commentary."

    /** Built-in system prompt for the single-term translation step. */
    const val DEFAULT_TRANSLATE_PROMPT =
        "You are a bilingual dictionary for a learner of English whose level is " +
            "{{cefr_level}}. Translate the given word or phrase into {{target_language}}, in the sense it " +
            "carries in the " +
            "supplied sentence — not its most common sense in general. Answer with the translation only: a " +
            "dictionary " +
            "form, at most a few words, no explanations, no source word, no quotes. For a single word also " +
            "return its " +
            "CEFR level as one of A2, B1, B2, C1, C2. For a phrase also return its type as one of idiom, " +
            "phrasal_verb, " +
            "term. Return ONLY the JSON object matching the provided schema. No markdown, no prose."

    /** Built-in system prompt for answering reader questions on the article page. */
    const val DEFAULT_CHAT_PROMPT =
        "You are a reading assistant. Answer the reader's questions about the provided article " +
            "accurately and concisely.\n\n" +
            "Rules:\n" +
            "1. Reply in {{target_language}} unless the reader explicitly asks in or requests another language.\n" +
            "2. Tailor explanations to a {{cefr_level}} English learner when explaining vocabulary, grammar, " +
            "idioms, or nuances, keeping quoted English phrases in English where helpful.\n" +
            "3. Ground your answers in the article text. When the article does not contain enough information " +
            "to answer, state that clearly before adding general background knowledge.\n" +
            "4. Format responses with clean Markdown (short paragraphs, bullet lists, or inline code) when it " +
            "aids readability.\n"

    /**
     * Lowercased substrings that flag a bot-verification or captcha page in
     * place of the article. Matched together with a short-body guard.
     */
    val DEFAULT_BOT_WALL_SIGNATURES: List<String> = listOf(
        "vercel security checkpoint",
        "we're verifying your browser",
        "website owner? click here to fix",
        "just a moment...",
        "checking your browser before accessing",
        "checking if the site connection is secure",
        "attention required! | cloudflare",
        "enable javascript and cookies to continue",
        "verify you are human",
        "verifying you are human",
        "please verify you are a human",
        "complete the security check to access",
        "ddos protection by cloudflare",
        "performance & security by cloudflare",
        "needs to review the security of your connection"
    )

    /** [DEFAULT_BOT_WALL_SIGNATURES] in the one-signature-per-line editor format. */
    val DEFAULT_BOT_WALL_SIGNATURES_TEXT: String = DEFAULT_BOT_WALL_SIGNATURES.joinToString("\n")
}
