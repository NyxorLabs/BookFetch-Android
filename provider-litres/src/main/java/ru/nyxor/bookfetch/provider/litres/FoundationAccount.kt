package ru.nyxor.bookfetch.provider.litres

internal enum class FoundationAccountState { SIGNED_OUT, SAVED_UNVERIFIED, STORAGE_UNAVAILABLE }
internal sealed interface FoundationAccountOutcome {
    data object Verified : FoundationAccountOutcome
    data object SignedOut : FoundationAccountOutcome
    data object NoSession : FoundationAccountOutcome
    data object StorageFailure : FoundationAccountOutcome
    data class Refused(val result: FoundationAuthResult) : FoundationAccountOutcome
}

/** Serializes login, restore and logout within the provider module.
 * No password or session values are exposed as UI state.
 */
internal class FoundationAccount(
    private val loginRequest: (String, String) -> FoundationAuthResult,
    private val restoreRequest: (FoundationSession) -> FoundationAuthResult,
    private val read: () -> FoundationSessionRead,
    private val save: (FoundationSession) -> Boolean,
    private val clear: () -> Boolean
) {
    constructor(auth: LitresFoundationAuth, store: FoundationSessionStore) :
        this(auth::login, auth::restore, store::read, store::save, store::clear)

    @Synchronized fun state(): FoundationAccountState = when (read()) {
        FoundationSessionRead.Missing -> FoundationAccountState.SIGNED_OUT
        FoundationSessionRead.Unavailable -> FoundationAccountState.STORAGE_UNAVAILABLE
        is FoundationSessionRead.Available -> FoundationAccountState.SAVED_UNVERIFIED
    }

    @Synchronized fun signIn(login: String, password: String): FoundationAccountOutcome =
        complete(loginRequest(login, password))

    @Synchronized fun restore(): FoundationAccountOutcome = when (val stored = read()) {
        FoundationSessionRead.Missing -> FoundationAccountOutcome.NoSession
        FoundationSessionRead.Unavailable -> FoundationAccountOutcome.StorageFailure
        is FoundationSessionRead.Available -> {
            val result = restoreRequest(stored.session)
            if (result is FoundationAuthResult.Verified &&
                (result.session.accountId != stored.session.accountId ||
                    result.session.appId != stored.session.appId)) {
                FoundationAccountOutcome.Refused(FoundationAuthResult.InvalidResponse)
            } else complete(result)
        }
    }

    @Synchronized fun signOut(): FoundationAccountOutcome =
        if (clear() && read() == FoundationSessionRead.Missing) FoundationAccountOutcome.SignedOut
        else FoundationAccountOutcome.StorageFailure

    private fun complete(result: FoundationAuthResult): FoundationAccountOutcome = when (result) {
        is FoundationAuthResult.Verified ->
            if (save(result.session)) FoundationAccountOutcome.Verified
            else FoundationAccountOutcome.StorageFailure
        else -> FoundationAccountOutcome.Refused(result)
    }
}
