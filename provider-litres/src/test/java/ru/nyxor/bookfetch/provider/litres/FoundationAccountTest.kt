package ru.nyxor.bookfetch.provider.litres

import org.junit.Assert.*
import org.junit.Test

class FoundationAccountTest {
    private fun session(sid: String = "fixture", uid: Long = 42) =
        FoundationSession("999", sid, "super", uid, emptyList())

    private class Fixture {
        var stored: FoundationSession? = null
        var unavailable = false
        var saveOk = true
        var clearOk = true
        var logins = 0
        var restores = 0
        var restoreResult: FoundationAuthResult =
            FoundationAuthResult.Verified(FoundationSession("999", "rotated", "super", 42, emptyList()))
        val account = FoundationAccount(
            { appId, _, _ ->
                logins++
                FoundationAuthResult.Verified(FoundationSession(appId, "initial", "super", 42, emptyList()))
            },
            { restores++; restoreResult },
            {
                if (unavailable) FoundationSessionRead.Unavailable
                else stored?.let { FoundationSessionRead.Available(it) } ?: FoundationSessionRead.Missing
            },
            { if (saveOk) { stored = it; true } else false },
            { if (clearOk) { stored = null; true } else false }
        )
    }

    @Test fun loginRestoreAndLogoutPersistOnlyVerifiedSession() {
        val f = Fixture()
        assertEquals(FoundationAccountOutcome.NoSession, f.account.restore())
        assertEquals(0, f.restores)
        assertEquals(FoundationAccountOutcome.Verified, f.account.signIn("999", "fixture", "fixture"))
        assertEquals("initial", f.stored!!.sid)
        assertEquals(FoundationAccountState.SAVED_UNVERIFIED, f.account.state())
        assertEquals(FoundationAccountOutcome.Verified, f.account.restore())
        assertEquals("rotated", f.stored!!.sid)
        assertEquals(1, f.logins)
        assertEquals(1, f.restores)
        assertEquals(FoundationAccountOutcome.SignedOut, f.account.signOut())
        assertEquals(FoundationAccountState.SIGNED_OUT, f.account.state())
    }

    @Test fun refusalOrAccountMismatchDoesNotOverwrite() {
        val f = Fixture()
        f.stored = session()
        f.restoreResult = FoundationAuthResult.Rejected(401)
        assertEquals(FoundationAccountOutcome.Refused(FoundationAuthResult.Rejected(401)), f.account.restore())
        assertEquals("fixture", f.stored!!.sid)
        f.restoreResult = FoundationAuthResult.Verified(session("other", 43))
        assertEquals(FoundationAccountOutcome.Refused(FoundationAuthResult.InvalidResponse), f.account.restore())
        assertEquals(42L, f.stored!!.accountId)
        assertEquals(0, f.logins)
    }

    @Test fun persistenceFailureNeverReportsVerified() {
        val f = Fixture()
        f.saveOk = false
        assertEquals(FoundationAccountOutcome.StorageFailure, f.account.signIn("999", "fixture", "fixture"))
        f.stored = session()
        assertEquals(FoundationAccountOutcome.StorageFailure, f.account.restore())
        assertEquals("fixture", f.stored!!.sid)
        f.clearOk = false
        assertEquals(FoundationAccountOutcome.StorageFailure, f.account.signOut())
    }

    @Test fun unreadableStorageDoesNotTriggerNetwork() {
        val f = Fixture()
        f.unavailable = true
        assertEquals(FoundationAccountState.STORAGE_UNAVAILABLE, f.account.state())
        assertEquals(FoundationAccountOutcome.StorageFailure, f.account.restore())
        assertEquals(0, f.restores)
        assertEquals(0, f.logins)
    }
}
