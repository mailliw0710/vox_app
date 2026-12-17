package br.com.voz.data

import br.com.voz.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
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

    /**
     * Chamado quando o servidor recusa o token (senha redefinida, conta
     * desativada, segredo trocado). Sem isso a pessoa ficava presa na lista
     * de contatos sem conexao e sem entender por que.
     */
    var onUnauthorized: (() -> Unit)? = null

    fun webSocketUrl(token: String): String {
        val scheme = if (baseUrl.startsWith("https")) "wss" else "ws"
        val host = baseUrl.substringAfter("://")
        return "$scheme://$host/ws?token=$token"
    }

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val jpegMedia = "image/jpeg".toMediaType()

    private suspend fun request(
        method: String,
        path: String,
        body: String? = null,
        authenticated: Boolean = true,
        reportUnauthorized: Boolean = true,
    ): String = execute(method, path, (body ?: "{}").toRequestBody(jsonMedia), authenticated, reportUnauthorized)
        .decodeToString()

    private suspend fun execute(
        method: String,
        path: String,
        body: RequestBody?,
        authenticated: Boolean = true,
        reportUnauthorized: Boolean = true,
    ): ByteArray = withContext(Dispatchers.IO) {
        val builder = Request.Builder().url("$baseUrl$path")
        when (method) {
            "GET" -> builder.get()
            "DELETE" -> builder.delete()
            else -> builder.method(method, body ?: "{}".toRequestBody(jsonMedia))
        }
        if (authenticated) {
            val token = session.token() ?: throw VozApiException("unauthorized", "Sessao expirada.")
            builder.header("Authorization", "Bearer $token")
        }

        try {
            client.newCall(builder.build()).execute().use { response ->
                val bytes = response.body?.bytes() ?: ByteArray(0)
                if (response.isSuccessful) return@withContext bytes
                val parsed = runCatching { json.decodeFromString<ApiError>(bytes.decodeToString()) }.getOrNull()
                val code = parsed?.error ?: "http_${response.code}"
                // So o token recusado derruba a sessao. Senha atual errada na
                // troca de senha tambem e 401, mas vem com outro codigo.
                if (authenticated && reportUnauthorized && code == "unauthorized") onUnauthorized?.invoke()
                throw VozApiException(code, parsed?.message ?: "O servidor respondeu ${response.code}.")
            }
        } catch (e: IOException) {
            throw VozApiException("network", "Sem conexao com o servidor.")
        }
    }

    /**
     * Cria a conta e para por ai: a sessao nao e salva. A pessoa volta para a
     * tela de entrada e faz login, que e o caminho que liga o socket e registra
     * o aparelho do jeito certo.
     */
    suspend fun signup(
        inviteCode: String,
        username: String,
        displayName: String,
        password: String,
    ): UserDto {
        val payload = SignupRequest(inviteCode.trim(), username.trim(), displayName.trim(), password, null)
        val body = json.encodeToString(SignupRequest.serializer(), payload)
        val res = request("POST", "/api/auth/signup", body, authenticated = false)
        return json.decodeFromString<AuthResponse>(res).user
    }

    suspend fun login(username: String, password: String, device: DevicePayload?): AuthResponse {
        val payload = LoginRequest(username.trim(), password, device)
        val body = json.encodeToString(LoginRequest.serializer(), payload)
        val res = request("POST", "/api/auth/login", body, authenticated = false)
        return json.decodeFromString<AuthResponse>(res).also { session.save(it) }
    }

    /** Avisa a administracao. A resposta e a mesma exista ou nao o usuario. */
    suspend fun forgotPassword(username: String) {
        val body = json.encodeToString(ForgotRequest.serializer(), ForgotRequest(username.trim()))
        request("POST", "/api/auth/forgot", body, authenticated = false)
    }

    /** O servidor devolve um token novo, porque o antigo cai junto com a senha. */
    suspend fun changePassword(currentPassword: String, newPassword: String): AuthResponse {
        val body = json.encodeToString(
            ChangePasswordRequest.serializer(),
            ChangePasswordRequest(currentPassword, newPassword),
        )
        val res = request("POST", "/api/auth/password", body)
        return json.decodeFromString<AuthResponse>(res).also { session.save(it) }
    }

    suspend fun me(): UserDto = json.decodeFromString<UserResponse>(request("GET", "/api/auth/me")).user

    suspend fun uploadAvatar(jpeg: ByteArray): UserDto {
        val res = execute("PUT", "/api/me/avatar", jpeg.toRequestBody(jpegMedia))
        return json.decodeFromString<UserResponse>(res.decodeToString()).user
    }

    suspend fun deleteAvatar(): UserDto =
        json.decodeFromString<UserResponse>(request("DELETE", "/api/me/avatar")).user

    suspend fun avatar(userId: Int): ByteArray = execute("GET", "/api/users/$userId/avatar", null)

    suspend fun registerDevice(payload: DevicePayload) {
        request("POST", "/api/auth/device", json.encodeToString(DevicePayload.serializer(), payload))
    }

    suspend fun logout() {
        val push = session.pushToken()
        val body = json.encodeToString(DevicePayload.serializer(), DevicePayload(pushToken = push))
        // Sessao ja recusada tambem passa por aqui: nao pode avisar de novo e entrar em loop.
        runCatching { request("POST", "/api/auth/logout", body, reportUnauthorized = false) }
        session.clear()
    }

    suspend fun contacts(): List<ContactDto> =
        json.decodeFromString<ContactsResponse>(request("GET", "/api/contacts")).contacts

    /** Manda o pedido de contato. A outra pessoa precisa aceitar. */
    suspend fun addContact(username: String): AddContactResponse {
        val body = json.encodeToString(AddContactRequest.serializer(), AddContactRequest(username))
        return json.decodeFromString<AddContactResponse>(request("POST", "/api/contacts", body))
    }

    suspend fun contactRequests(): ContactRequestsResponse =
        json.decodeFromString<ContactRequestsResponse>(request("GET", "/api/contacts/requests"))

    suspend fun acceptRequest(id: Int) {
        request("POST", "/api/contacts/requests/$id/accept")
    }

    suspend fun declineRequest(id: Int) {
        request("POST", "/api/contacts/requests/$id/decline")
    }

    suspend fun cancelRequest(id: Int) {
        request("DELETE", "/api/contacts/requests/$id")
    }

    /** Tira da lista dos dois lados. */
    suspend fun removeContact(id: Int) {
        request("DELETE", "/api/contacts/$id")
    }

    /** Bloquear: desfaz o contato e a pessoa nao consegue mais mandar pedido. */
    suspend fun blockContact(id: Int) {
        request("POST", "/api/contacts/$id/block")
    }

    suspend fun unblock(id: Int) {
        request("DELETE", "/api/contacts/$id/block")
    }

    suspend fun blocked(): List<RequestUserDto> =
        json.decodeFromString<BlockedResponse>(request("GET", "/api/contacts/blocked")).blocked

    suspend fun groups(): List<GroupDto> =
        json.decodeFromString<GroupsResponse>(request("GET", "/api/groups")).groups

    suspend fun createGroup(name: String) {
        val body = json.encodeToString(CreateGroupRequest.serializer(), CreateGroupRequest(name.trim()))
        request("POST", "/api/groups", body)
    }

    suspend fun deleteGroup(id: Int) {
        request("DELETE", "/api/groups/$id")
    }

    /** Define, troca ou tira (senha vazia) a senha da sala do grupo. */
    suspend fun setGroupPassword(id: Int, password: String) {
        val body = json.encodeToString(SetGroupPasswordRequest.serializer(), SetGroupPasswordRequest(password))
        request("PUT", "/api/groups/$id/password", body)
    }

    suspend fun history(limit: Int = 50): List<CallDto> =
        json.decodeFromString<CallsResponse>(request("GET", "/api/calls?limit=$limit")).calls
}
