package ru.nyxor.bookfetch.provider.litres

import ru.nyxor.bookfetch.provider.CatalogFailure

/** Stable phase codes only: no raw server response, credentials or URLs. */
internal object FoundationAudioDiagnostics {
    fun <T> at(phase: String, action: () -> T): T = try { action() }
    catch (e: CatalogFailure) {
        if (e.code in setOf("unavailable", "invalid")) throw CatalogFailure(phase)
        throw e
    }
}
