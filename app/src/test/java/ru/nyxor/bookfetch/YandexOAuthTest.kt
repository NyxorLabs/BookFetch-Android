package ru.nyxor.bookfetch

import org.junit.Assert.*
import org.junit.Test

class YandexOAuthTest {
    private val state = "a".repeat(43)
    private val valid = "https://oauth.yandex.ru/verification_code#state=$state&access_token=synthetic-test-token&expires_in=3600&token_type=bearer"
    @Test fun validResult() {
        assertEquals(3600L, YandexOAuth.parseResult(valid, state).expiresIn)
        assertEquals("synthetic-test-token", YandexOAuth.parseResult(valid, state).token)
    }
    @Test fun uniqueState() {
        assertEquals(43, YandexOAuth.newState().length)
        assertNotEquals(YandexOAuth.newState(), YandexOAuth.newState())
    }
    @Test fun authorizationUsesOfficialHost() {
        assertTrue(YandexOAuth.authorizationUrl("own-client", state).startsWith("https://oauth.yandex.ru/authorize?"))
        assertFalse(YandexOAuth.validClientId("client&scope=other"))
    }
    @Test fun rejectsInvalidResults() {
        listOf(valid.replace("oauth.yandex.ru", "evil.example"),
            valid.replace("https:", "http:"),
            valid.replace(state, "b".repeat(43)),
            "$valid&access_token=duplicate",
            valid.replace("expires_in=3600", "expires_in=0"),
            valid.replace("token_type=bearer", "token_type=other"),
            "$valid&error=access_denied",
            valid.replace("/verification_code", "/other")
        ).forEach { assertTrue(runCatching { YandexOAuth.parseResult(it, state) }.isFailure) }
    }
}
