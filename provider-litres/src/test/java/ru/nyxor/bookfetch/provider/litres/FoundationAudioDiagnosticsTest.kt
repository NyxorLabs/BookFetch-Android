package ru.nyxor.bookfetch.provider.litres

import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.CatalogFailure

class FoundationAudioDiagnosticsTest {
    @Test fun distinguishesAccessManifestAndLinkFailures() {
        for (phase in listOf("audio_access","audio_manifest","audio_link")) {
            for (code in listOf("unavailable","invalid")) {
                val error = assertThrows(CatalogFailure::class.java) {
                    FoundationAudioDiagnostics.at(phase) { throw CatalogFailure(code) }
                }
                assertEquals(phase,error.code)
            }
        }
    }

    @Test fun preservesAuthAndRetrySemantics() {
        for (code in listOf("auth","network","rate","protected")) {
            val error = assertThrows(CatalogFailure::class.java) {
                FoundationAudioDiagnostics.at("audio_manifest") { throw CatalogFailure(code) }
            }
            assertEquals(code,error.code)
        }
        assertEquals(42,FoundationAudioDiagnostics.at("audio_access") { 42 })
    }
}
