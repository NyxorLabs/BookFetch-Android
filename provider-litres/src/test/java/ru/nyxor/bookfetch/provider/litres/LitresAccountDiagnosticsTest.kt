package ru.nyxor.bookfetch.provider.litres

import org.junit.Assert.*
import org.junit.Test

class LitresAccountDiagnosticsTest {
    @Test fun rejectionCodeSurvivesAccountAdapterAndClearsOnNextOperation() {
        var response = """{"success":false,"error_code":101043}"""
        var calls = 0
        val auth = LitresAuth(LitresRequestFields {
            mapOf("app" to "fixture", "time" to "fixture", "sha" to "fixture")
        }, LitresAuthTransport { calls++; response })
        val account = LitresAccount(auth, { LitresSessionRead.Missing },
            { error("Unexpected save") }, { true })
        assertEquals(LitresAccountOutcome.REJECTED, account.signIn("fixture", "fixture"))
        assertEquals(101043, account.lastRejectionCode())
        assertEquals(1, calls)
        response = """{"success":true,"auth":{"success":false,"error_code":101013}}"""
        assertEquals(LitresAccountOutcome.REJECTED, account.signIn("fixture", "fixture"))
        assertEquals(101013, account.lastRejectionCode())
        assertEquals(2, calls)
        assertEquals(LitresAccountOutcome.INVALID_INPUT, account.signIn("", "fixture"))
        assertNull(account.lastRejectionCode())
        assertEquals(2, calls)
    }

    @Test fun missingCodeIsNotInventedAndLogoutClearsDiagnostics() {
        var response = """{"success":false}"""
        val auth = LitresAuth(LitresRequestFields {
            mapOf("app" to "fixture", "time" to "fixture", "sha" to "fixture")
        }, LitresAuthTransport { response })
        val account = LitresAccount(auth, { LitresSessionRead.Missing }, { false }, { true })
        assertEquals(LitresAccountOutcome.REJECTED, account.signInPin("1234"))
        assertNull(account.lastRejectionCode())
        response = """{"success":false,"error_code":101014}"""
        assertEquals(LitresAccountOutcome.REJECTED, account.signInPin("1234"))
        assertEquals(101014, account.lastRejectionCode())
        assertEquals(LitresAccountOutcome.SIGNED_OUT, account.signOut())
        assertNull(account.lastRejectionCode())
    }
}
