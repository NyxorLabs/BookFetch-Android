package ru.nyxor.bookfetch.provider.litres

import org.junit.Assert.*
import org.junit.Test

class LitresBrowserCheckTest {
    @Test fun recognizesOnlyAccountResponseShape() {
        assertTrue(LitresBrowserCheckProtocol.hasAccount("""{"status":200,"payload":{"data":{"id":42}}}"""))
        assertTrue(LitresBrowserCheckProtocol.hasAccount("""{"status":200,"payload":{"data":{"profile":{"email":"fixture@example.invalid"}}}}"""))
        for (raw in listOf("html", "{}", """{"status":200,"payload":{"data":{}}}""",
            """{"status":401,"payload":{"data":{"id":42}}}""")) {
            assertFalse(LitresBrowserCheckProtocol.hasAccount(raw))
        }
    }
    @Test fun refusesUnknownOrDeniedResponses() {
        assertEquals(LitresBrowserCheckResult.SIGN_IN_REQUIRED, LitresBrowserCheckProtocol.http(401))
        assertEquals(LitresBrowserCheckResult.REFUSED, LitresBrowserCheckProtocol.http(403))
        assertEquals(LitresBrowserCheckResult.REFUSED, LitresBrowserCheckProtocol.http(429))
        assertEquals(LitresBrowserCheckResult.UNAVAILABLE, LitresBrowserCheckProtocol.http(503))
        assertEquals(LitresBrowserCheckResult.VERIFIED, LitresBrowserCheckProtocol.response("true"))
        assertEquals(LitresBrowserCheckResult.UNRECOGNIZED, LitresBrowserCheckProtocol.response("null"))
        assertEquals(LitresBrowserCheckResult.UNRECOGNIZED, LitresBrowserCheckProtocol.response("false"))
    }
}
