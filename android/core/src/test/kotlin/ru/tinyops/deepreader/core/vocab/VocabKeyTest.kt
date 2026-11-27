package ru.tinyops.deepreader.core.vocab

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.model.lemmaOf

/**
 * Pins normalization and key building against the golden table shared with the
 * server and the web client. The table is read from the repository so it stays
 * the single source of truth.
 */
class VocabKeyTest {
    @Test
    fun matchesTheSharedGoldenTableForNormalization() {
        val vectors = goldenTable().getValue("normalize").jsonArray
        assertTrue(vectors.isNotEmpty(), "golden table holds no normalize vectors")
        for (vector in vectors) {
            val input = vector.jsonObject.getValue("in").jsonPrimitive.content
            val expected = vector.jsonObject.getValue("out").jsonPrimitive.content
            assertEquals(expected, normalize(input), "normalize($input)")
        }
    }

    @Test
    fun matchesTheSharedGoldenTableForEntryKeys() {
        val vectors = goldenTable().getValue("keys").jsonArray
        assertTrue(vectors.isNotEmpty(), "golden table holds no key vectors")
        for (vector in vectors) {
            val fields = vector.jsonObject
            val kind = fields.getValue("kind").jsonPrimitive.content
            val lang = fields.getValue("lang").jsonPrimitive.content
            val base = fields.getValue("base").jsonPrimitive.content
            val expected = fields.getValue("out").jsonPrimitive.content
            assertEquals(expected, buildEntryKey(kind, lang, base), "buildEntryKey($kind, $lang, $base)")
        }
    }

    @Test
    fun fallsBackToTheLowercasedTextWhenTheLemmaIsOmitted() {
        assertEquals("home", lemmaOf(token("Home")))
        assertEquals("home", lemmaOf(token("Home").copy(lemma = "")))
    }

    @Test
    fun usesTheLemmaWhenPresent() {
        assertEquals("child", lemmaOf(token("children", lemma = "child")))
    }

    @Test
    fun keysAWordOnItsLemmaSoAnyInflectionLandsOnOneEntry() {
        assertEquals("word:ru:child", wordEntryKey("ru", token("Children", lemma = "child")))
        assertEquals("word:ru:child", wordEntryKey("ru", token("child")))
    }

    @Test
    fun joinsTheLemmasOfAPhraseRange() {
        assertEquals("phrase:ru:spill the bean", phraseEntryKey("ru", phraseTokens(), 1, 3))
    }

    @Test
    fun foldsAnInflectedPhraseVariantOntoTheSameEntry() {
        val inflected =
            listOf(
                token("spilling", index = 0, lemma = "spill"),
                token("the", index = 1),
                token("beans", index = 2, lemma = "bean")
            )
        assertEquals(phraseEntryKey("ru", phraseTokens(), 1, 3), phraseEntryKey("ru", inflected, 0, 2))
    }

    @Test
    fun returnsAnEmptyKeyForABadRange() {
        val tokens = phraseTokens()
        assertEquals("", phraseEntryKey("ru", tokens, -1, 2))
        assertEquals("", phraseEntryKey("ru", tokens, 3, 1))
        assertEquals("", phraseEntryKey("ru", tokens, 0, 99))
    }

    private fun goldenTable() = Json.parseToJsonElement(resolveGoldenFile().readText()).jsonObject

    private fun phraseTokens() = listOf(
        token("He", index = 0),
        token("spilled", index = 1, lemma = "spill"),
        token("the", index = 2),
        token("beans", index = 3, lemma = "bean"),
        token("again", index = 4)
    )

    private fun resolveGoldenFile(): File {
        val start = File(System.getProperty("user.dir")).absoluteFile
        var directory: File? = start
        while (directory != null) {
            val candidate = File(directory, "internal/vocab/testdata/normalize_golden.json")
            if (candidate.isFile) return candidate
            directory = directory.parentFile
        }
        error(
            "Shared vocabulary golden file not found: expected " +
                "internal/vocab/testdata/normalize_golden.json in $start or one of its parents. " +
                "Run :core:test from the android/core project directory of the repository."
        )
    }
}

private fun token(text: String, index: Int = 0, lemma: String? = null): Token =
    Token(index = index, text = text, start = 0, end = text.length, lemma = lemma)
