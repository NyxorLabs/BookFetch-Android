package ru.nyxor.bookfetch.provider.litres

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class LitresAuthTest {
    private val fields = LitresRequestFields {
        mapOf("app" to "test-app", "time" to "test-time", "sha" to "test-sha")
    }

    @Test fun passwordRequestAndOpaqueSession() {
        val auth = LitresAuth(fields, LitresAuthTransport { body ->
            val request = body.getJSONArray("requests").getJSONObject(0)
            assertEquals("w_create_sid", request.getString("func"))
            assertEquals("test-app", body.getString("app"))
            assertEquals("example", request.getJSONObject("param").getString("login"))
            assertEquals("synthetic", request.getJSONObject("param").getString("pwd"))
            """{"success":true,"auth":{"success":true,"sid":"opaque-session"}}"""
        })
        val result = auth.password("example", "synthetic") as LitresAuthResult.Authenticated
        assertEquals("opaque-session", result.session.sid)
        assertFalse(result.session.toString().contains("opaque-session"))
    }

    @Test fun pinPreservesLeadingZero() {
        val auth = LitresAuth(fields, LitresAuthTransport { body ->
            val request = body.getJSONArray("requests").getJSONObject(0)
            assertEquals("w_pin_authorise", request.getString("func"))
            assertEquals("012345", request.getJSONObject("param").getString("otpin"))
            """{"success":true,"auth":{"success":false,"error_code":101121}}"""
        })
        assertEquals(LitresAuthResult.Rejected(101121), auth.pin("012345"))
    }

    @Test fun invalidInputAndMissingConfigurationDoNotCallNetwork() {
        val noNetwork = LitresAuthTransport { error("Unexpected network call") }
        val auth = LitresAuth(LitresRequestFields { emptyMap() }, noNetwork)
        assertEquals(LitresAuthResult.InvalidInput, auth.pin("12x"))
        assertEquals(LitresAuthResult.InvalidInput, auth.password("", "synthetic"))
        assertEquals(LitresAuthResult.ConfigurationRequired, auth.pin("1234"))
    }

    @Test fun invalidResponsesCannotCreateSession() {
        for (raw in listOf("invalid", """{"success":true}""",
            """{"success":true,"auth":{"success":true,"sid":""}}""",
            """{"success":true,"auth":{"success":"true","sid":"test"}}""",
            """{"success":true,"auth":{"success":true,"sid":123}}""")) {
            val auth = LitresAuth(fields, LitresAuthTransport { raw })
            assertEquals(LitresAuthResult.InvalidResponse, auth.pin("1234"))
        }
    }

    @Test fun transportAndServerFailuresAreDistinct() {
        val offline = LitresAuth(fields, LitresAuthTransport { throw IOException() })
        assertEquals(LitresAuthResult.TransportFailure, offline.pin("1234"))
        val rejected = LitresAuth(fields, LitresAuthTransport {
            """{"success":false,"error_code":101043}"""
        })
        assertEquals(LitresAuthResult.Rejected(101043), rejected.pin("1234"))
    }
}
