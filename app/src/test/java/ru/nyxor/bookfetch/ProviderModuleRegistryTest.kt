package ru.nyxor.bookfetch

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import ru.nyxor.bookfetch.provider.*

class ProviderModuleRegistryTest {
    private fun catalog(key: String) = object : BookProvider {
        override val id = key
        override suspend fun search(query: String, cursor: String?) = SearchPage(emptyList())
        override suspend fun acquisitions(bookId: String) = emptyList<Acquisition>()
    }

    private fun account(key: String) = object : ProviderAccountUi {
        override val providerId = key
        override fun registerLogin(activity: ComponentActivity): (() -> Unit)? = null
        @Composable override fun Badge() {}
        @Composable override fun Status() {}
        @Composable override fun Description() {}
        @Composable override fun Content(onLogin: () -> Unit) {}
    }

    private fun request(provider: String) = ProviderDownloadRequest(
        "job",provider,"same-id","Title",BookKind.TEXT,true,null,0,null,null,null,false,null,null,null
    )

    @Test fun dispatchesOnlyToOwningSource() = runBlocking {
        val visited = mutableListOf<String>()
        fun source(id: String) = ProviderModule(catalog(id), account(id),
            ProviderTransfer { job, folder, progress ->
                assertEquals(id,job.providerId)
                assertEquals("same-id",job.bookId)
                assertEquals("folder",folder)
                visited += id
                progress(EpubProgress("fixture",1))
                SavedEpub(id,1)
            })
        val registry = ProviderModuleRegistry(listOf(source("a"),source("b"),ProviderModule(catalog("public"))))
        assertEquals(setOf("a","b"),registry.transferIds)
        assertEquals(listOf("a","b","public"),registry.catalogs.all().map { it.id })
        assertEquals("a",registry.accounts.get("a")?.providerId)
        assertNull(registry.accounts.get("public"))
        assertEquals("b",registry.download(request("b"),"folder") { assertEquals("fixture",it.stage) }.uri)
        assertEquals("a",registry.download(request("a"),"folder") {}.uri)
        for (id in listOf("public","missing")) {
            val failure = runCatching { registry.download(request(id),null) {} }.exceptionOrNull()
            assertEquals("unavailable",(failure as? EpubFailure)?.code)
        }
        assertEquals(listOf("b","a"),visited)
    }

    @Test fun emptyRegistryDoesNotProvideSources() = runBlocking {
        val registry = ProviderModuleRegistry(emptyList())
        assertTrue(registry.catalogs.all().isEmpty())
        assertTrue(registry.transferIds.isEmpty())
        assertNull(registry.accounts.get("a"))
        val failure = runCatching { registry.download(request("a"),null) {} }.exceptionOrNull()
        assertEquals("unavailable",(failure as? EpubFailure)?.code)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsDuplicateIds() {
        ProviderModuleRegistry(listOf(ProviderModule(catalog("a")),ProviderModule(catalog("a"))))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsForeignAccount() {
        ProviderModuleRegistry(listOf(ProviderModule(catalog("a"),account("b"))))
    }
}
