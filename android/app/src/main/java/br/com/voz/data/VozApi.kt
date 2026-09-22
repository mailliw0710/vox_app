package br.com.voz.data

import br.com.voz.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class VozApiException(val code: String, override val message: String) : Exception(message)

/**
 * Camada unica de acesso ao servidor. Nada no app fala HTTP direto:
 * assim trocar de endereco, adicionar cabecalho ou tratar 401 acontece num lugar so.
 */
class VozApi(
    private val session: Session,
    private val baseUrl: String = BuildConfig.SERVER_URL.trimEnd('/'),
) {

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    val httpClient: OkHttpClient get() = client

    fun webSocketUrl(token: String): String {
        val scheme = if (baseUrl.startsWith("https")) "wss" else "ws"
        val host = baseUrl.substringAfter("://")
        return "$scheme://$host/ws?token=$token"
    }

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private suspend fun request(
        method: String,
        path: String,
        body: String? = null,
        authenticated: Boolean = true,
    ): String = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url("$baseUrl$path")
        when (method) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete()
            else -> builder.method(method, (body ?: "{}").toRequestBody(jsonMedia))
        }
        if (authenticated) {
            val token = session.token() ?: throw VozApiException("unauthorized", "Sessao expirada.")
            builder.header("Authorization", "Bearer $token")
        }

        try {
            client.newCall(builder.build()).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (response.isSuccessful) return@withContext text
                val parsed = runCatching { json.decodeFromString<ApiError>(text) }.getOrNull()
                throw VozApiException(
                    parsed?.error ?: "http_${response.code}",
                    parsed?.message ?: "O servidor respondeu ${response.code}.",
                )
            }
        } catch (e: IOException) {
            throw VozApiException("network", "Sem conexao com o servidor.")
        }
    }

    suspend fun signup(
        inviteCode: String,
        username: String,
        displayName: String,
        password: String,
        device: DevicePayload?,
    ): AuthResponse {
        val payload = SignupRequest(inviteCode.trim(), username.trim(), displayName.trim(), password, device)
        val body = json.encodeToString(SignupRequest.serializer(), payload)
        val res = request("POST", "/api/auth/signup", body, authenticated = false)
        return json.decodeFromString<AuthResponse>(res).also { session.save(it) }
    }

    suspend fun login(username: String, password: String, device: DevicePayload?): AuthResponse {
        val payload = LoginRequest(username.trim(), password, device)
        val body = json.encodeToString(LoginRequest.serializer(), payload)
        val res = request("POST", "/api/auth/login", body, authenticated = false)
        return json.decodeFromString<AuthResponse>(res).also { session.save(it) }
    }

    suspend fun registerDevice(payload: DevicePayload) {
        request("POST", "/api/auth/device", json.encodeToString(DevicePayload.serializer(), payload))
    }

    suspend fun logout() {
        val push = session.pushToken()
        val body = json.encodeToString(DevicePayload.serializer(), DevicePayload(pushToken = push))
        runCatching { request("POST", "/api/auth/logout", body) }
        session.clear()
    }

    suspend fun contacts(): List<ContactDto> =
        json.decodeFromString<ContactsResponse>(request("GET", "/api/contacts")).contacts

    suspend fun addContact(username: String, alias: String? = null) {
        val body = json.encodeToString(AddContactRequest.serializer(), AddContactRequest(username, alias))
        request("POST", "/api/contacts", body)
    }

    suspend fun removeContact(id: Int) {
        request("DELETE", "/api/contacts/$id")
    }

    suspend fun history(limit: Int = 50): List<CallDto> =
        json.decodeFromString<CallsResponse>(request("GET", "/api/calls?limit=$limit")).calls
}
