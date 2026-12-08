package ru.nyxor.bookfetch

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.*

class ProviderAccountRegistryTest {
    private fun source(key: String) = object : BookProvider {
        override val id = key
        override suspend fun search(query: String, cursor: String?) = SearchPage(emptyList())
        override suspend fun acquisitions(bookId: String) = emptyList<Acquisition>()
    }

    private fun account(key: String) = object : ProviderAccountUi {
        override val providerId = key
        override fun registerLogin(activity: ComponentActivity): (() -> Unit)? = error("No Activity in unit test")
        @Composable override fun Badge() {}
        @Composable override fun Status() {}
        @Composable override fun Description() {}
        @Composable override fun Content(onLogin: () -> Unit) {}
    }

    @Test fun resolvesOnlyMatchingSourceAccounts() {
        val a = account("a")
        val b = account("b")
        val registry = ProviderAccountRegistry(ProviderRegistry(listOf(source("a"),source("b"),source("public"))),listOf(a,b))
        assertSame(a, registry.get("a"))
        assertSame(b, registry.get("b"))
        assertNull(registry.get("public"))
        assertNull(registry.get("missing"))
        assertNull(ProviderAccountRegistry(ProviderRegistry()).get("a"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsAccountWithoutSource() {
        ProviderAccountRegistry(ProviderRegistry(),listOf(account("a")))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsDuplicateAccountIds() {
        ProviderAccountRegistry(ProviderRegistry(listOf(source("a"))),listOf(account("a"),account("a")))
    }
}
