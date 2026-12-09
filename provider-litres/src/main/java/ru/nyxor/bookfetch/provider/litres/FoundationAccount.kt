package ru.nyxor.bookfetch.provider.litres

import ru.nyxor.bookfetch.provider.CatalogFailure
import ru.nyxor.bookfetch.provider.EbookFormat

// Registered application identifier; not a password or API secret.
internal const val LITRES_FOUNDATION_APP_ID = "1"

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
    private val loginRequest: (String, String, String) -> FoundationAuthResult,
    private val restoreRequest: (FoundationSession) -> FoundationAuthResult,
    private val read: () -> FoundationSessionRead,
    private val save: (FoundationSession) -> Boolean,
    private val clear: () -> Boolean,
    private val libraryRequest: (FoundationSession, FoundationLibraryQuery) -> FoundationLibraryResult =
        { _, _ -> FoundationLibraryResult.Refused(FoundationAuthResult.ConfigurationRequired) },
    private val ebookRequest: (FoundationSession, String, EbookFormat?) -> FoundationEbookResult =
        { _, _, _ -> throw CatalogFailure("unavailable") },
    private val audioRequest: (FoundationSession, String, String?, String?, Boolean) -> FoundationAudioResult =
        { _, _, _, _, _ -> throw CatalogFailure("unavailable") },
    private val seriesRequest: (FoundationSession, String, String) -> FoundationSeriesResult =
        { _, _, _ -> throw CatalogFailure("unavailable") },
    private val seriesMembershipRequest: (FoundationSession, String) -> FoundationSeriesMembershipResult =
        { _, _ -> throw CatalogFailure("unavailable") }
) {
    constructor(store: FoundationSessionStore) : this(
        { appId, login, password -> LitresFoundationAuth(appId).login(login, password) },
        { session -> LitresFoundationAuth(LITRES_FOUNDATION_APP_ID).restore(session) },
        store::read, store::save, store::clear,
        { session, query -> LitresFoundationAuth(LITRES_FOUNDATION_APP_ID).library(session, query) },
        { session, id, format -> LitresFoundationAuth(LITRES_FOUNDATION_APP_ID).ebookExport(session,id,format) },
        { session, id, chapter, variant, discover -> LitresFoundationAuth(LITRES_FOUNDATION_APP_ID).audioExport(session,id,chapter,variant,discover) },
        { session, id, seriesId -> LitresFoundationAuth(LITRES_FOUNDATION_APP_ID).seriesForBook(session,id,seriesId) },
        { session, id -> LitresFoundationAuth(LITRES_FOUNDATION_APP_ID).seriesMemberships(session,id) }
    )

    @Synchronized fun state(): FoundationAccountState = when (read()) {
        FoundationSessionRead.Missing -> FoundationAccountState.SIGNED_OUT
        FoundationSessionRead.Unavailable -> FoundationAccountState.STORAGE_UNAVAILABLE
        is FoundationSessionRead.Available -> FoundationAccountState.SAVED_UNVERIFIED
    }

    @Synchronized fun signIn(login: String, password: String): FoundationAccountOutcome =
        complete(loginRequest(LITRES_FOUNDATION_APP_ID, login, password))

    @Synchronized fun restore(): FoundationAccountOutcome = when (val stored = read()) {
        FoundationSessionRead.Missing -> FoundationAccountOutcome.NoSession
        FoundationSessionRead.Unavailable -> FoundationAccountOutcome.StorageFailure
        is FoundationSessionRead.Available -> {
            if (stored.session.appId != LITRES_FOUNDATION_APP_ID) {
                FoundationAccountOutcome.Refused(FoundationAuthResult.ConfigurationRequired)
            } else {
                val result = restoreRequest(stored.session)
                if (result is FoundationAuthResult.Verified &&
                    (result.session.accountId != stored.session.accountId ||
                        result.session.appId != stored.session.appId)) {
                    FoundationAccountOutcome.Refused(FoundationAuthResult.InvalidResponse)
                } else complete(result)
            }
        }
    }

    @Synchronized fun library(query: FoundationLibraryQuery): FoundationLibraryResult =
        when (val stored = read()) {
            FoundationSessionRead.Missing -> FoundationLibraryResult.NoSession
            FoundationSessionRead.Unavailable -> FoundationLibraryResult.StorageFailure
            is FoundationSessionRead.Available -> {
                if (stored.session.appId != LITRES_FOUNDATION_APP_ID)
                    FoundationLibraryResult.Refused(FoundationAuthResult.ConfigurationRequired)
                else when (val result = libraryRequest(stored.session, query)) {
                    is FoundationLibraryResult.Loaded -> {
                        if (result.session.accountId != stored.session.accountId ||
                            result.session.appId != LITRES_FOUNDATION_APP_ID)
                            FoundationLibraryResult.Refused(FoundationAuthResult.InvalidResponse)
                        else if (!save(result.session)) FoundationLibraryResult.StorageFailure
                        else result
                    }
                    else -> result
                }
            }
        }

    @Synchronized fun ebookExport(bookId: String, format: EbookFormat? = null): FoundationEbookResult {
        val stored = (read() as? FoundationSessionRead.Available)?.session ?: throw CatalogFailure("auth")
        if (stored.appId != LITRES_FOUNDATION_APP_ID) throw CatalogFailure("auth")
        val result = ebookRequest(stored,bookId,format)
        if (result.session.accountId != stored.accountId || result.session.appId != stored.appId)
            throw CatalogFailure("invalid")
        if (!save(result.session)) throw CatalogFailure("auth")
        return result
    }

    @Synchronized fun audioExport(bookId: String, chapterId: String? = null,
        variant: String? = null, discover: Boolean = false): FoundationAudioResult {
        val stored = (read() as? FoundationSessionRead.Available)?.session ?: throw CatalogFailure("auth")
        if (stored.appId != LITRES_FOUNDATION_APP_ID) throw CatalogFailure("auth")
        val result = audioRequest(stored,bookId,chapterId,variant,discover)
        if (result.session.accountId != stored.accountId || result.session.appId != stored.appId)
            throw CatalogFailure("invalid")
        if (!save(result.session)) throw CatalogFailure("auth")
        return result
    }

    @Synchronized fun seriesMemberships(bookId: String): FoundationSeriesMembershipResult {
        val stored = (read() as? FoundationSessionRead.Available)?.session ?: throw CatalogFailure("auth")
        if (stored.appId != LITRES_FOUNDATION_APP_ID) throw CatalogFailure("auth")
        val result = seriesMembershipRequest(stored,bookId)
        if (result.session.accountId != stored.accountId || result.session.appId != stored.appId)
            throw CatalogFailure("invalid")
        if (!save(result.session)) throw CatalogFailure("auth")
        return result
    }

    @Synchronized fun seriesForBook(bookId: String, seriesId: String): FoundationSeriesResult {
        val stored = (read() as? FoundationSessionRead.Available)?.session ?: throw CatalogFailure("auth")
        if (stored.appId != LITRES_FOUNDATION_APP_ID) throw CatalogFailure("auth")
        val result = seriesRequest(stored,bookId,seriesId)
        if (result.session.accountId != stored.accountId || result.session.appId != stored.appId)
            throw CatalogFailure("invalid")
        if (!save(result.session)) throw CatalogFailure("auth")
        return result
    }

    @Synchronized fun signOut(): FoundationAccountOutcome =
        if (clear() && read() == FoundationSessionRead.Missing) FoundationAccountOutcome.SignedOut
        else FoundationAccountOutcome.StorageFailure

    private fun complete(result: FoundationAuthResult): FoundationAccountOutcome = when (result) {
        is FoundationAuthResult.Verified ->
            if (result.session.appId != LITRES_FOUNDATION_APP_ID)
                FoundationAccountOutcome.Refused(FoundationAuthResult.InvalidResponse)
            else if (save(result.session)) FoundationAccountOutcome.Verified
            else FoundationAccountOutcome.StorageFailure
        else -> FoundationAccountOutcome.Refused(result)
    }
}
