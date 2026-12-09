package com.erisdor.gnotes.update

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.erisdor.gnotes.data.SecretCipher
import kotlinx.coroutines.flow.first

private val Context.updateStore by preferencesDataStore("updates")

/** When the last check ran and which release the user put off. */
interface UpdatePrefs {
    suspend fun lastCheckMillis(): Long
    suspend fun setLastCheck(millis: Long)
    suspend fun skippedTag(): String?
    suspend fun setSkippedTag(tag: String?)
    /** Optional read-only Forgejo token, for a server that wants sign-in even to read a public repository. */
    suspend fun token(): String?
    suspend fun setToken(token: String?)
}

/** Kept across sign-out. The token is stored only as Keystore ciphertext, never sent anywhere but the release host. */
class DataStoreUpdatePrefs(private val context: Context, private val cipher: SecretCipher) : UpdatePrefs {
    private val tokenKey = stringPreferencesKey("token")
    private val last = longPreferencesKey("last_check")
    private val skipped = stringPreferencesKey("skipped_tag")

    override suspend fun lastCheckMillis(): Long = context.updateStore.data.first()[last] ?: 0L
    override suspend fun setLastCheck(millis: Long) { context.updateStore.edit { it[last] = millis } }
    override suspend fun skippedTag(): String? = context.updateStore.data.first()[skipped]
    override suspend fun setSkippedTag(tag: String?) {
        context.updateStore.edit { if (tag == null) it.remove(skipped) else it[skipped] = tag }
    }
    override suspend fun token(): String? = context.updateStore.data.first()[tokenKey]?.let(cipher::decrypt)
    override suspend fun setToken(token: String?) {
        context.updateStore.edit { if (token.isNullOrBlank()) it.remove(tokenKey) else it[tokenKey] = cipher.encrypt(token.trim()) }
    }
}
