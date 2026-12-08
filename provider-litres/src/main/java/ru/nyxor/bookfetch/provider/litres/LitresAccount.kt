package ru.nyxor.bookfetch.provider.litres

internal enum class LitresAccountState { SIGNED_OUT, SAVED_UNVERIFIED, STORAGE_UNAVAILABLE }
internal enum class LitresAccountOutcome {
    SAVED, SIGNED_OUT, CONFIGURATION_REQUIRED, INVALID_INPUT, REJECTED,
    NETWORK_FAILURE, INVALID_RESPONSE, STORAGE_FAILURE
}

/** No credentials or SID in UI state. Local persistence does not prove a live session. */
internal class LitresAccount(
    private val auth: LitresAuth?,
    private val read: () -> LitresSessionRead,
    private val save: (LitresSession) -> Boolean,
    private val clear: () -> Boolean
) {
    val configured: Boolean get() = auth != null
    private var rejectionCode: Int? = null

    @Synchronized fun lastRejectionCode(): Int? = rejectionCode

    @Synchronized fun state(): LitresAccountState = when (read()) {
        LitresSessionRead.Missing -> LitresAccountState.SIGNED_OUT
        LitresSessionRead.Unavailable -> LitresAccountState.STORAGE_UNAVAILABLE
        is LitresSessionRead.Available -> LitresAccountState.SAVED_UNVERIFIED
    }

    @Synchronized fun signIn(login: String, password: String): LitresAccountOutcome =
        complete(auth?.password(login, password) ?: LitresAuthResult.ConfigurationRequired)

    @Synchronized fun signInPin(pin: String): LitresAccountOutcome =
        complete(auth?.pin(pin) ?: LitresAuthResult.ConfigurationRequired)

    @Synchronized fun signOut(): LitresAccountOutcome {
        rejectionCode = null
        return if (clear() && read() == LitresSessionRead.Missing) LitresAccountOutcome.SIGNED_OUT
        else LitresAccountOutcome.STORAGE_FAILURE
    }

    private fun complete(result: LitresAuthResult): LitresAccountOutcome {
        rejectionCode = (result as? LitresAuthResult.Rejected)?.code
        return when (result) {
        is LitresAuthResult.Authenticated ->
            if (save(result.session)) LitresAccountOutcome.SAVED else LitresAccountOutcome.STORAGE_FAILURE
        is LitresAuthResult.Rejected -> LitresAccountOutcome.REJECTED
        LitresAuthResult.ConfigurationRequired -> LitresAccountOutcome.CONFIGURATION_REQUIRED
        LitresAuthResult.InvalidInput -> LitresAccountOutcome.INVALID_INPUT
        LitresAuthResult.TransportFailure -> LitresAccountOutcome.NETWORK_FAILURE
        LitresAuthResult.InvalidResponse -> LitresAccountOutcome.INVALID_RESPONSE
        }
    }
}
