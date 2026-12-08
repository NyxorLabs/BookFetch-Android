package ru.nyxor.bookfetch.provider.litres

import org.junit.Assert.*
import org.junit.Test

class LitresBrowserPolicyTest {
    @Test fun permitsOfficialHttpsOrigins() {
        for (url in listOf("https://litres.ru/", "https://www.litres.ru/",
            "https://www.litres.ru:443/pages/", "https://auth.litres.ru/")) {
            assertTrue(url, LitresBrowserPolicy.allows(url))
        }
    }
    @Test fun deniesUnexpectedOriginsAndSchemes() {
        for (url in listOf("http://www.litres.ru/", "file:///data/local",
            "javascript:alert(1)", "https://litres.ru.example.invalid/",
            "https://evil-litres.ru/", "https://litres.ru@evil.invalid/",
            "https://evil.invalid@litres.ru/", "https://litres.ru:444/",
            "https://litres.ru%2eexample.invalid/", "//litres.ru/")) {
            assertFalse(url, LitresBrowserPolicy.allows(url))
        }
    }
}
