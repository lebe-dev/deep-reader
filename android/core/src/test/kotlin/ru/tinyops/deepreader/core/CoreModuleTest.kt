package ru.tinyops.deepreader.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive

class CoreModuleTest {
    @Test
    fun moduleNameIsStable() {
        assertEquals("deep-reader-core", CoreModule.NAME)
    }

    @Test
    fun serializationAndCoroutinesAreAvailable() = runTest {
        val decoded = Json.parseToJsonElement("""{"module":"core"}""") as JsonObject

        assertEquals("core", decoded["module"]?.jsonPrimitive?.content)
    }
}
