package ru.tinyops.deepreader.data.auth

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import ru.tinyops.deepreader.core.model.PasskeyBeginResponse
import ru.tinyops.deepreader.core.serialization.DeepReaderJson

class PasskeyCeremonyJsonTest {

    @Test
    fun unwrapsTheInnerPublicKeyObject() {
        val response = beginResponse(LOGIN_BEGIN)

        val publicKey = PasskeyCeremonyJson.publicKeyOptions(response)
        val unwrapped = DeepReaderJson.parseToJsonElement(publicKey).jsonObject

        assertEquals("Y2hhbGxlbmdl", unwrapped["challenge"]?.jsonPrimitive?.content)
        assertEquals("reader.example", unwrapped["rp"]?.jsonObject?.get("id")?.jsonPrimitive?.content)
        assertFalse(publicKey.startsWith("\""), "the options must be a JSON object, not a quoted string")
    }

    @Test
    fun rejectsABeginResponseWithoutPublicKeyOptions() {
        val response = beginResponse("""{"ceremony_id":"cer-1","options":{}}""")

        assertFailsWith<PasskeyWireException> { PasskeyCeremonyJson.publicKeyOptions(response) }
    }

    @Test
    fun loginCredentialIsEmbeddedAsRawJson() {
        val request = PasskeyCeremonyJson.loginFinishRequest("cer-1", AUTHENTICATION_RESPONSE)
        val body = DeepReaderJson.encodeToString(request)

        assertTrue(body.contains("\"credential\":{"), "credential must be a nested object: $body")
        val credential = DeepReaderJson.parseToJsonElement(body).jsonObject["credential"]!!.jsonObject
        assertEquals(credential, DeepReaderJson.parseToJsonElement(AUTHENTICATION_RESPONSE).jsonObject)
        assertEquals("cer-1", request.ceremonyId)
    }

    @Test
    fun preservesBase64UrlCredentialValuesVerbatim() {
        val request = PasskeyCeremonyJson.loginFinishRequest("cer-1", AUTHENTICATION_RESPONSE)
        val body = DeepReaderJson.encodeToString(request)
        val credential = DeepReaderJson.parseToJsonElement(body).jsonObject["credential"]!!.jsonObject
        val response = credential["response"]!!.jsonObject

        assertEquals("eyJ0eXBlIjoid2ViYXV0aG4uZ2V0In0", response["clientDataJSON"]?.jsonPrimitive?.content)
        assertEquals("MEUCIQ-_abc", response["signature"]?.jsonPrimitive?.content)
        assertTrue(body.contains("MEUCIQ-_abc"), "base64url symbols must not be rewritten: $body")
    }

    @Test
    fun registrationKeepsTheChosenName() {
        val request = PasskeyCeremonyJson.registerFinishRequest("cer-2", REGISTRATION_RESPONSE, "Pixel 11 Pro")
        val body = DeepReaderJson.encodeToString(request)
        val document = DeepReaderJson.parseToJsonElement(body).jsonObject

        assertEquals("cer-2", request.ceremonyId)
        assertEquals("Pixel 11 Pro", document["name"]?.jsonPrimitive?.content)
        val response = document["credential"]!!.jsonObject["response"]!!.jsonObject
        assertTrue(response.containsKey("attestationObject"))
        assertTrue(body.contains("\"credential\":{"))
    }

    @Test
    fun rejectsACredentialThatIsNotJson() {
        assertFailsWith<PasskeyWireException> {
            PasskeyCeremonyJson.loginFinishRequest("cer-1", "not json")
        }
    }

    private fun beginResponse(json: String): PasskeyBeginResponse = DeepReaderJson.decodeFromString(json)

    private companion object {
        const val LOGIN_BEGIN = """
            {"ceremony_id":"cer-1","options":{"publicKey":{
              "challenge":"Y2hhbGxlbmdl",
              "rp":{"id":"reader.example","name":"Deep Reader"},
              "allowCredentials":[{"type":"public-key","id":"dGVzdC1jcmVk"}],
              "timeout":300000,
              "userVerification":"required"
            }}}
        """

        /** The shape Credential Manager reports in `authenticationResponseJson`. */
        const val AUTHENTICATION_RESPONSE = """
            {"id":"dGVzdC1jcmVk","rawId":"dGVzdC1jcmVk","type":"public-key",
             "response":{"clientDataJSON":"eyJ0eXBlIjoid2ViYXV0aG4uZ2V0In0",
                         "authenticatorData":"SZYN5YgOjGh0NBcPZHZgW4_krrmihjLHmVzzuoMdl2M",
                         "signature":"MEUCIQ-_abc","userHandle":null},
             "clientExtensionResults":{},"authenticatorAttachment":"platform"}
        """

        /** The shape Credential Manager reports in `registrationResponseJson`. */
        const val REGISTRATION_RESPONSE = """
            {"id":"bmV3LWNyZWQ","rawId":"bmV3LWNyZWQ","type":"public-key",
             "response":{"clientDataJSON":"eyJ0eXBlIjoid2ViYXV0aG4uY3JlYXRlIn0",
                         "attestationObject":"o2NmbXRkbm9uZQ",
                         "transports":["internal"]},
             "clientExtensionResults":{},"authenticatorAttachment":"platform"}
        """
    }
}
