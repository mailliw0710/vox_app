package br.com.voz.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class UserDto(
    val id: Int,
    val username: String,
    val displayName: String,
    val isAdmin: Boolean = false,
    val disabled: Boolean = false,
    val mustChangePassword: Boolean = false,
    val avatarVersion: Long? = null,
)

@Serializable
data class UserResponse(val user: UserDto)

@Serializable
data class ForgotRequest(val username: String)

@Serializable
data class ChangePasswordRequest(val currentPassword: String, val newPassword: String)

@Serializable
data class AuthResponse(val token: String, val user: UserDto)

@Serializable
data class DevicePayload(
    val pushToken: String? = null,
    val platform: String = "android",
    val model: String? = null,
    val appVersion: String? = null,
)

@Serializable
data class SignupRequest(
    val inviteCode: String,
    val username: String,
    val displayName: String,
    val password: String,
    val device: DevicePayload? = null,
)

@Serializable
data class LoginRequest(
    val username: String,
    val password: String,
    val device: DevicePayload? = null,
)

@Serializable
data class ContactDto(
    val id: Int,
    val username: String,
    val displayName: String,
    val disabled: Boolean = false,
    val avatarVersion: Long? = null,
    val online: Boolean = false,
)

@Serializable
data class ContactsResponse(val contacts: List<ContactDto>)

@Serializable
data class AddContactRequest(val username: String, val alias: String? = null)

/** Resposta de adicionar: "pending" (pedido enviado) ou "accepted" (ja viraram contato). */
@Serializable
data class AddContactResponse(val status: String, val user: UserDto)

@Serializable
data class RequestUserDto(
    val id: Int,
    val username: String,
    val displayName: String,
    val avatarVersion: Long? = null,
)

@Serializable
data class BlockedResponse(val blocked: List<RequestUserDto> = emptyList())

@Serializable
data class ContactRequestDto(val id: Int, val createdAt: String, val user: RequestUserDto)

@Serializable
data class ContactRequestsResponse(
    val incoming: List<ContactRequestDto> = emptyList(),
    val outgoing: List<ContactRequestDto> = emptyList(),
)

@Serializable
data class ApiError(val error: String, val message: String)

@Serializable
data class IceServerDto(
    val urls: List<String>,
    val username: String? = null,
    val credential: String? = null,
)

@Serializable
data class ParticipantDto(
    val userId: Int,
    val username: String,
    val displayName: String,
    val state: String,
    val avatarVersion: Long? = null,
    val muted: Boolean = false,
    val joinedAt: String? = null,
    val leftAt: String? = null,
)

@Serializable
data class CallDto(
    val id: String,
    val kind: String,
    val state: String,
    val initiatorId: Int,
    val topic: String? = null,
    val createdAt: String,
    val answeredAt: String? = null,
    val endedAt: String? = null,
    val endReason: String? = null,
    val groupId: Int? = null,
    val participants: List<ParticipantDto> = emptyList(),
) {
    /** Sala de grupo ("room") e chamada em grupo aparecem igual na tela. */
    val isGroup: Boolean get() = kind == "group" || kind == "room"
    val isRoom: Boolean get() = kind == "room"
}

@Serializable
data class GroupMemberDto(val userId: Int, val displayName: String, val avatarVersion: Long? = null)

@Serializable
data class GroupLiveDto(
    val callId: String,
    val count: Int,
    val participants: List<GroupMemberDto> = emptyList(),
)

@Serializable
data class GroupCreatorDto(val id: Int, val displayName: String)

@Serializable
data class GroupDto(
    val id: Int,
    val name: String,
    val createdAt: String,
    val createdBy: GroupCreatorDto? = null,
    val canDelete: Boolean = false,
    val canSetPassword: Boolean = false,
    val hasPassword: Boolean = false,
    val live: GroupLiveDto? = null,
)

@Serializable
data class GroupsResponse(val groups: List<GroupDto>)

@Serializable
data class CreateGroupRequest(val name: String)

/** Senha vazia tira a senha e deixa a sala aberta de novo. */
@Serializable
data class SetGroupPasswordRequest(val password: String)

@Serializable
data class CallsResponse(val calls: List<CallDto>)

@Serializable
data class PeerPlanDto(
    val userId: Int,
    val displayName: String,
    val state: String,
    val shouldOffer: Boolean,
)

@Serializable
data class MediaPlanDto(
    val mode: String = "mesh",
    val peers: List<PeerPlanDto> = emptyList(),
    // Modo "sfu": sala do LiveKit. O token so vem para quem ja atendeu.
    val url: String? = null,
    val token: String? = null,
    val room: String? = null,
)

@Serializable
data class CallerDto(val id: Int, val displayName: String, val username: String, val avatarVersion: Long? = null)

@Serializable
data class LimitsDto(
    val maxGroupParticipants: Int = 4,
    val ringTimeoutSeconds: Int = 45,
)

/** Amostra de qualidade lida do WebRTC e mandada ao servidor durante a chamada. */
@Serializable
data class StatsSample(
    val rttMs: Double? = null,
    val jitterMs: Double? = null,
    val packetLossPct: Double? = null,
    val audioLevel: Double? = null,
    val network: String? = null,
    val relayed: Boolean = false,
)

@Serializable
data class SignalPayload(
    val kind: String,
    val sdp: String? = null,
    val candidate: String? = null,
    @SerialName("sdpMid") val sdpMid: String? = null,
    @SerialName("sdpMLineIndex") val sdpMLineIndex: Int? = null,
)
