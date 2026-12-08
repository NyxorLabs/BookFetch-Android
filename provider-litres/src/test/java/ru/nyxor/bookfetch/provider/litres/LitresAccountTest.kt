package ru.nyxor.bookfetch.provider.litres

import org.junit.Assert.*
import org.junit.Test

class LitresAccountTest {
    @Test fun missingConfigurationNeverSavesCredentials() {
        val account = LitresAccount(null, { LitresSessionRead.Missing },
            { error("Unexpected save") }, { true })
        assertFalse(account.configured)
        assertEquals(LitresAccountState.SIGNED_OUT, account.state())
        assertEquals(LitresAccountOutcome.CONFIGURATION_REQUIRED, account.signIn("fixture", "fixture"))
        assertEquals(LitresAccountOutcome.CONFIGURATION_REQUIRED, account.signInPin("1234"))
    }

    @Test fun syntheticSignInSavesOnlySessionAndLocalLogoutClearsIt() {
        val auth = LitresAuth(LitresRequestFields {
            mapOf("app" to "fixture", "time" to "fixture", "sha" to "fixture")
        }, LitresAuthTransport { """{"success":true,"auth":{"success":true,"sid":"synthetic"}}""" })
        var stored: LitresSession? = null
        val account = LitresAccount(auth,
            { stored?.let { LitresSessionRead.Available(it) } ?: LitresSessionRead.Missing },
            { stored = it; true }, { stored = null; true })
        assertTrue(account.configured)
        assertEquals(LitresAccountOutcome.SAVED, account.signInPin("1234"))
        assertEquals("synthetic", stored?.sid)
        assertEquals(LitresAccountState.SAVED_UNVERIFIED, account.state())
        assertEquals(LitresAccountOutcome.SIGNED_OUT, account.signOut())
        assertEquals(LitresAccountState.SIGNED_OUT, account.state())
    }

    @Test fun unavailableStorageAndFailedClearAreNotReportedAsLogout() {
        val account = LitresAccount(null, { LitresSessionRead.Unavailable }, { false }, { true })
        assertEquals(LitresAccountState.STORAGE_UNAVAILABLE, account.state())
        assertEquals(LitresAccountOutcome.STORAGE_FAILURE, account.signOut())
    }

    @Test fun failedPersistenceDoesNotReportSavedSession() {
        val auth = LitresAuth(LitresRequestFields {
            mapOf("app" to "fixture", "time" to "fixture", "sha" to "fixture")
        }, LitresAuthTransport { """{"success":true,"auth":{"success":true,"sid":"synthetic"}}""" })
        val account = LitresAccount(auth, { LitresSessionRead.Missing }, { false }, { true })
        assertEquals(LitresAccountOutcome.STORAGE_FAILURE, account.signInPin("1234"))
    }
}
