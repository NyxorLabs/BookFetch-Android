package ru.nyxor.bookfetch

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import ru.nyxor.bookfetch.provider.ProviderRegistry

/** Source-owned Android presentation; never exposes credentials to the host. */
interface ProviderAccountUi {
    val providerId: String
    /** Register before STARTED; return only a login action. */
    fun registerLogin(activity: ComponentActivity): (() -> Unit)?
    @Composable fun Badge()
    @Composable fun Status()
    @Composable fun Description()
    @Composable fun Content(onLogin: () -> Unit)
    /** Compact source cards keep credentials and actions inside the owning module.
     * Older/prototype providers retain their existing account controls. */
    @Composable fun CompactContent(onLogin: () -> Unit,onLibrary: () -> Unit,
        diagnostics: @Composable () -> Unit) {
        SourceAccountAdvanced {
            Content(onLogin)
            diagnostics()
        }
    }
}

class ProviderAccountRegistry(
    providers: ProviderRegistry, accounts: List<ProviderAccountUi> = emptyList()
) {
    private val entries = accounts.associateBy { it.providerId }
    init {
        require(entries.size == accounts.size) { "Duplicate account provider ID" }
        require(entries.keys.all { providers.get(it) != null }) { "Account without registered provider" }
    }
    fun get(id: String): ProviderAccountUi? = entries[id]
    fun registerLogins(activity: ComponentActivity): Map<String, () -> Unit> =
        entries.mapNotNull { (id, account) -> account.registerLogin(activity)?.let { id to it } }.toMap()
}
