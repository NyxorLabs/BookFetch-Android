package ru.nyxor.bookfetch

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class YandexProfileTest {
    @Test fun checksClientAndProfile() {
        val profile = YandexProfileParser.parse(JSONObject("""{"id":"123","client_id":"test","display_name":"Reader","default_avatar_id":"123/abc"}"""), "test")
        assertEquals("Reader", profile.name)
        assertEquals("https://avatars.yandex.net/get-yapic/123/abc/islands-retina-50", profile.avatarUrl)
    }
    @Test fun rejectsWrongClient() {
        assertTrue(runCatching {
            YandexProfileParser.parse(JSONObject("""{"id":"123","client_id":"other"}"""), "test")
        }.isFailure)
    }
    @Test fun ignoresUntrustedAvatar() {
        assertNull(YandexProfileParser.parse(JSONObject("""{"id":"123","client_id":"test","default_avatar_id":"https://evil.example/x"}"""), "test").avatarUrl)
    }
}
