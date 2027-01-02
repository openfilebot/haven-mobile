package haven.mobile.core.cache.mirror

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.blockedOwnersDataStore by preferencesDataStore(name = "haven_blocked_owners")

/**
 * Publisher addresses this wallet blocked from the details ("i") sheet, kept on
 * the device only. A block is a private feed filter: every item whose owner is
 * blocked leaves the library feed, and blocking also drops any follow of the
 * same publisher (handled by the caller). Scoped per identity like
 * [FollowStore]; addresses are stored lowercased.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class BlockedOwnersStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val walletSession: WalletSession,
) {
    private fun scopedKey(walletLower: String?) =
        stringSetPreferencesKey(
            if (walletLower.isNullOrBlank()) "blocked_owners" else "blocked_owners/$walletLower",
        )

    private fun walletLower(): String? =
        walletSession.address.value?.trim()?.lowercase()?.takeIf { it.isNotBlank() }

    /** Lowercased publisher addresses blocked by the connected wallet; empty while disconnected. */
    val blockedOwners: Flow<Set<String>> =
        walletSession.address.flatMapLatest { address ->
            val lower = address?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            if (lower == null) {
                flowOf(emptySet())
            } else {
                forWallet(lower)
            }
        }

    /** Bind the settings list to the identity displayed, including during a switch. */
    fun forWallet(address: String): Flow<Set<String>> {
        val key = scopedKey(address.trim().lowercase())
        return context.blockedOwnersDataStore.data.map { it[key] ?: emptySet() }
    }

    /** Drops [walletAddress]'s blocks (disconnect / identity removal). */
    suspend fun clearFor(walletAddress: String) {
        val key = scopedKey(walletAddress.trim().lowercase())
        context.blockedOwnersDataStore.edit { prefs -> prefs.remove(key) }
    }

    /** Block or unblock [owner] for the connected wallet. No wallet, no write. */
    suspend fun setBlocked(owner: String, blocked: Boolean, expectedWallet: String? = null) {
        val lower = walletLower() ?: return
        if (expectedWallet != null && !lower.equals(expectedWallet.trim(), ignoreCase = true)) return
        val target = owner.trim().lowercase().takeIf { it.isNotBlank() } ?: return
        val key = scopedKey(lower)
        context.blockedOwnersDataStore.edit { prefs ->
            val current = prefs[key] ?: emptySet()
            prefs[key] = if (blocked) current + target else current - target
        }
    }
}
