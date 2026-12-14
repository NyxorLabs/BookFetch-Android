package ru.nyxor.bookfetch.provider.litres

import org.junit.Assert.*
import java.io.IOException
import java.io.EOFException
import java.io.InterruptedIOException
import java.net.UnknownHostException
import java.net.SocketTimeoutException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import javax.net.ssl.SSLException
import org.junit.Test
import ru.nyxor.bookfetch.provider.CatalogFailure
import ru.nyxor.bookfetch.EpubFailure

class FoundationAudioDiagnosticsTest {
    @Test fun m4bTransferDiagnosticsUseOnlyFixedCategoriesAndNumericStatus() {
        val secret = "https://example.invalid/private?token=synthetic-secret"
        val cases = listOf(
            UnknownHostException(secret) to "dns",
            SSLException(secret) to "tls",
            SocketTimeoutException(secret) to "timeout",
            NoRouteToHostException(secret) to "route",
            ConnectException(secret) to "connect",
            ProtocolException(secret) to "protocol",
            EOFException(secret) to "eof",
            InterruptedIOException(secret) to "interrupted_io",
            IOException(secret) to "io"
        )
        for((error,category) in cases) {
            assertEquals(category,FoundationAudioDiagnostics.transferIoCategory(error))
            assertEquals("format=m4b phase=connect failure=$category",
                FoundationAudioDiagnostics.transferIoMessage(error,false))
            assertEquals("format=m4b phase=body failure=$category",
                FoundationAudioDiagnostics.transferIoMessage(error,true))
        }
        assertEquals("format=m4b phase=response http=503",FoundationAudioDiagnostics.transferHttpMessage(503))
        assertEquals("format=m4b phase=response http=unknown",FoundationAudioDiagnostics.transferHttpMessage(999))
        assertEquals("format=m4b phase=response_or_body result=network",
            FoundationAudioDiagnostics.transferFailureMessage("network",true))
        assertEquals("format=m4b phase=connect result=other",
            FoundationAudioDiagnostics.transferFailureMessage(secret,false))
    }

    @Test fun explicitTransferFailuresSurviveBothIoCatchLayers() {
        for(code in listOf("auth","unavailable","rate","audio_origin","audio_invalid",
            "protected","storage_full","audio_cache","network")) {
            val original=EpubFailure(code)
            val inner=FoundationAudioDiagnostics.preserveTransferFailure(original,"audio_cache")
            val outer=FoundationAudioDiagnostics.preserveTransferFailure(inner,"network")
            assertSame(original,outer)
            assertEquals(code,outer.code)
        }
        val disk=FoundationAudioDiagnostics.preserveTransferFailure(IOException("fixture"),"audio_cache")
        assertEquals("audio_cache",disk.code)
        assertSame(disk,FoundationAudioDiagnostics.preserveTransferFailure(disk,"network"))
        assertEquals("network",FoundationAudioDiagnostics.preserveTransferFailure(
            IOException("fixture"),"network").code)
    }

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
