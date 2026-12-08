package ru.nyxor.bookfetch.provider.litres

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class LitresFoundationAuthTest {
    private class Fixture {
        val requests = mutableListOf<Request>()
        var loginCode = 200
        var challenge = false
        var available = false
        var profileId = 42
        var transportFailure = false

        fun client(appId: String = "999") = LitresFoundationAuth(appId) { req ->
            requests.add(req)
            if (transportFailure) throw java.io.IOException("fixture")
            val path = req.url.encodedPath
            val response = Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                .code(if (path.endsWith("/auth/login")) loginCode else 200).message("fixture")
            val body = when {
                path == "/" -> {
                    response.header("Set-Cookie", "supersid=fixture-super; Path=/; Secure")
                    "<html></html>"
                }
                path.endsWith("/auth/socials") -> {
                    response.header("Request-Session-Id", "fixture-guest")
                    "{}"
                }
                path.endsWith("/auth/login-available") -> envelope("""{"available":$available}""")
                path.endsWith("/auth/login") -> {
                    if (challenge) response.header("Captcha-Required", "true")
                    envelope("""{"sid":"fixture-auth"}""")
                }
                path.endsWith("/users/me") -> {
                    response.header("Request-Session-Id", "fixture-rotated")
                    envelope("""{"id":$profileId}""")
                }
                else -> error("Unexpected endpoint")
            }
            response.body(body.toResponseBody()).build()
        }
    }

    @Test fun loginVerifiesProfileAndKeepsRotatedSession() {
        val f = Fixture()
        val result = f.client().login("fixture-user", "fixture-password")
            as FoundationAuthResult.Verified
        assertEquals(5, f.requests.size)
        assertEquals("fixture-rotated", result.session.sid)
        assertEquals("fixture-super", result.session.supersid)
        assertEquals(42L, result.session.accountId)
        assertEquals("999", f.requests[3].header("app-id"))
        assertEquals("fixture-guest", f.requests[3].header("Session-Id"))
        assertEquals("fixture-auth", f.requests[4].header("Session-Id"))
        assertNull(f.requests[3].header("Cookie")) // host-only cookie must not cross hosts
        assertNull(f.requests[3].header("Ab-Tests-Flags"))
        val buffer = Buffer()
        f.requests[3].body!!.writeTo(buffer)
        assertEquals("fixture-password", org.json.JSONObject(buffer.readUtf8()).getString("password"))
    }

    @Test fun restoreChecksSameProfileWithoutPassword() {
        val f = Fixture()
        val result = f.client().login("fixture-user", "fixture-password")
            as FoundationAuthResult.Verified
        f.requests.clear()
        assertTrue(f.client().restore(result.session) is FoundationAuthResult.Verified)
        assertEquals(1, f.requests.size)
        assertEquals("GET", f.requests.single().method)
        assertNull(f.requests.single().body)
        f.profileId = 43
        assertEquals(FoundationAuthResult.InvalidResponse, f.client().restore(result.session))
    }

    @Test fun rejectsUnknownAccountBeforePassword() {
        val f = Fixture()
        f.available = true
        assertEquals(FoundationAuthResult.InvalidResponse, f.client().login("user", "password"))
        assertEquals(3, f.requests.size)
    }

    @Test fun refusalDoesNotRetryOrReadProfile() {
        val f = Fixture()
        f.loginCode = 401
        assertEquals(FoundationAuthResult.Rejected(401), f.client().login("user", "password"))
        assertEquals(4, f.requests.size)
    }

    @Test fun challengeStopsImmediately() {
        val f = Fixture()
        f.challenge = true
        assertEquals(FoundationAuthResult.ChallengeRequired, f.client().login("user", "password"))
        assertEquals(4, f.requests.size)
    }

    @Test fun invalidConfigurationAndInputNeverUseNetwork() {
        val f = Fixture()
        assertEquals(FoundationAuthResult.ConfigurationRequired, f.client("").login("user", "password"))
        assertEquals(FoundationAuthResult.InvalidInput, f.client().login("", "password"))
        assertTrue(f.requests.isEmpty())
    }

    @Test fun networkFailureDoesNotRetry() {
        val f = Fixture()
        f.transportFailure = true
        assertEquals(FoundationAuthResult.TransportFailure, f.client().login("user", "password"))
        assertEquals(1, f.requests.size)
    }

    private companion object {
        fun envelope(data: String) = """{"status":200,"error":null,"payload":{"data":$data}}"""
    }
}
