package ru.nyxor.bookfetch.provider.litres

import org.junit.Assert.*
import org.junit.Test

class LitresUnsignedQaTest {
    @Test fun unsignedModeIsExplicitAndDoesNotInventApplicationCredentials() {
        val fields = LitresRequestFields { mapOf("time" to "2026-12-08T08:00:00Z") }
        var calls = 0
        val transport = LitresAuthTransport { body ->
            calls++
            assertFalse(body.has("app"))
            assertFalse(body.has("sha"))
            assertEquals("2026-12-08T08:00:00Z", body.getString("time"))
            assertEquals("w_create_sid", body.getJSONArray("requests").getJSONObject(0).getString("func"))
            """{"success":true,"auth":{"success":true,"sid":"synthetic"}}"""
        }
        assertEquals(LitresAuthResult.ConfigurationRequired, LitresAuth(fields, transport).password("fixture", "fixture"))
        assertEquals(0, calls)
        assertTrue(LitresAuth(fields, transport, unsignedQa = true).password("fixture", "fixture") is LitresAuthResult.Authenticated)
        assertEquals(1, calls)
    }

    @Test fun unsignedModeDoesNotAcceptPartialApplicationCredentials() {
        val auth = LitresAuth(LitresRequestFields { mapOf("time" to "test", "app" to "test") },
            LitresAuthTransport { error("Unexpected network call") }, unsignedQa = true)
        assertEquals(LitresAuthResult.ConfigurationRequired, auth.pin("1234"))
    }

    @Test fun rejectionIsNotRetried() {
        var calls = 0
        val auth = LitresAuth(LitresRequestFields { mapOf("time" to "test") },
            LitresAuthTransport { calls++; """{"success":false,"error_code":101043}""" },
            unsignedQa = true)
        assertEquals(LitresAuthResult.Rejected(101043), auth.pin("1234"))
        assertEquals(1, calls)
    }
}
