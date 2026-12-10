package com.erisdor.gnotes.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.erisdor.gnotes.model.Session
import kotlinx.coroutines.flow.first

private val Context.sessionStore by preferencesDataStore("session")

/** URL and names in DataStore; the API key only as Keystore ciphertext. A key that can't be decrypted means signed out. */
class SessionStore(private val context: Context, private val cipher: SecretCipher) {
    private val url = stringPreferencesKey("url")
    private val user = stringPreferencesKey("user")
    private val name = stringPreferencesKey("name")
    private val token = stringPreferencesKey("token")
    private val cookie = stringPreferencesKey("cookie")
    private val keyId = stringPreferencesKey("key_id")

    suspend fun load(): Session? {
        val p = context.sessionStore.data.first()
        val sealed = p[token] ?: return null
        val plain = cipher.decrypt(sealed) ?: return null
        // A v0.1 install has no cookie: its session is asked to sign in again, so the app's own routes work.
        val cookiePlain = p[cookie]?.let { cipher.decrypt(it) } ?: return null
        return Session(p[url] ?: return null, plain, p[user].orEmpty(), p[name] ?: p[user].orEmpty(), cookiePlain, p[keyId])
    }

    /** The last server address, to prefill the sign-in screen. */
    suspend fun lastUrl(): String = context.sessionStore.data.first()[url].orEmpty()

    suspend fun save(s: Session) {
        context.sessionStore.edit {
            it[url] = s.baseUrl; it[user] = s.username; it[name] = s.displayName; it[token] = cipher.encrypt(s.token)
            s.cookie?.let { c -> it[cookie] = cipher.encrypt(c) }
            if (s.keyId != null) it[keyId] = s.keyId else it.remove(keyId)
        }
    }

    /** Forget the key but keep the address. */
    suspend fun clear() {
        context.sessionStore.edit { it.remove(token); it.remove(cookie); it.remove(user); it.remove(name); it.remove(keyId) }
    }
}
