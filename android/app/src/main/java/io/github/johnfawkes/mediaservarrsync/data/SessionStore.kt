package io.github.johnfawkes.mediaservarrsync.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** A signed-in server. */
data class Session(val serverUrl: String, val token: String)

data class AlertSettings(val enabled: Boolean, val lastSeenFailureId: Long)

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "servarr_sync")

class SessionStore(context: Context, private val cipher: TokenCipher) {
    private val store = context.applicationContext.dataStore

    private object Keys {
        val serverUrl = stringPreferencesKey("server_url")
        val token = stringPreferencesKey("token_enc")
        val lastServer = stringPreferencesKey("last_server_url")
        val alerts = booleanPreferencesKey("alerts_enabled")
        val lastFailure = longPreferencesKey("last_seen_failure_id")
    }

    val session: Flow<Session?> = store.data.map { p ->
        val url = p[Keys.serverUrl] ?: return@map null
        val token = p[Keys.token]?.let(cipher::decrypt) ?: return@map null
        Session(url, token)
    }

    /** The last server signed in to, to prefill the sign-in screen. */
    val lastServerUrl: Flow<String> = store.data.map { it[Keys.lastServer].orEmpty() }

    val alerts: Flow<AlertSettings> = store.data.map {
        AlertSettings(it[Keys.alerts] ?: true, it[Keys.lastFailure] ?: 0L)
    }

    suspend fun current(): Session? = session.first()

    suspend fun signIn(serverUrl: String, token: String) {
        store.edit {
            it[Keys.serverUrl] = serverUrl
            it[Keys.lastServer] = serverUrl
            it[Keys.token] = cipher.encrypt(token)
            it.remove(Keys.lastFailure)       // new server: start notifications from now
        }
    }

    suspend fun signOut() {
        store.edit {
            it.remove(Keys.serverUrl)
            it.remove(Keys.token)
            it.remove(Keys.lastFailure)
        }
    }

    suspend fun setAlertsEnabled(enabled: Boolean) {
        store.edit { it[Keys.alerts] = enabled }
    }

    suspend fun setLastSeenFailure(id: Long) {
        store.edit { it[Keys.lastFailure] = id }
    }
}
