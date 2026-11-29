package br.com.voz.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "voz_session")

/**
 * Guarda token e identidade. O token e longo de proposito: um app de ligacao
 * que pede login toda semana perde chamada, e o controle real de acesso esta
 * no servidor, que desativa a pessoa e derruba a sessao na hora.
 */
class Session(private val context: Context) {

    private val keyToken = stringPreferencesKey("token")
    private val keyUserId = intPreferencesKey("user_id")
    private val keyUsername = stringPreferencesKey("username")
    private val keyDisplayName = stringPreferencesKey("display_name")
    private val keyPushToken = stringPreferencesKey("push_token")
    private val keyBatteryAsked = stringPreferencesKey("battery_asked")
    private val keyMustChangePassword = stringPreferencesKey("must_change_password")
    // Fica depois de sair: e o que faz a tela abrir no login, e nao no cadastro,
    // para quem ja tem conta neste aparelho.
    private val keyLastUsername = stringPreferencesKey("last_username")

    val tokenFlow: Flow<String?> = context.dataStore.data.map { it[keyToken] }
    val userIdFlow: Flow<Int?> = context.dataStore.data.map { it[keyUserId] }

    /** Senha provisoria dada pela administracao: o app so libera depois de trocar. */
    val mustChangePasswordFlow: Flow<Boolean> = context.dataStore.data.map { it[keyMustChangePassword] == "1" }

    suspend fun token(): String? = context.dataStore.data.first()[keyToken]
    suspend fun userId(): Int? = context.dataStore.data.first()[keyUserId]
    suspend fun displayName(): String? = context.dataStore.data.first()[keyDisplayName]
    suspend fun pushToken(): String? = context.dataStore.data.first()[keyPushToken]
    suspend fun lastUsername(): String? = context.dataStore.data.first()[keyLastUsername]
    suspend fun batteryPromptShown(): Boolean = context.dataStore.data.first()[keyBatteryAsked] == "1"

    suspend fun save(auth: AuthResponse) {
        context.dataStore.edit {
            it[keyToken] = auth.token
            it[keyUserId] = auth.user.id
            it[keyUsername] = auth.user.username
            it[keyLastUsername] = auth.user.username
            it[keyDisplayName] = auth.user.displayName
            it[keyMustChangePassword] = if (auth.user.mustChangePassword) "1" else "0"
        }
    }

    suspend fun savePushToken(token: String) {
        context.dataStore.edit { it[keyPushToken] = token }
    }

    suspend fun markBatteryPromptShown() {
        context.dataStore.edit { it[keyBatteryAsked] = "1" }
    }

    suspend fun clear() {
        context.dataStore.edit { prefs ->
            prefs.remove(keyToken)
            prefs.remove(keyUserId)
            prefs.remove(keyUsername)
            prefs.remove(keyDisplayName)
            prefs.remove(keyMustChangePassword)
        }
    }
}
