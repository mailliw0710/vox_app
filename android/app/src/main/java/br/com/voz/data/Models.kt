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
)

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
)

@Serializable
data class ContactsResponse(val contacts: List<ContactDto>)

@Serializable
data class AddContactRequest(val username: String, val alias: String? = null)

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
    val participants: List<ParticipantDto> = emptyList(),
) {
    val isGroup: Boolean get() = kind == "group"
}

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
)

@Serializable
data class CallerDto(val id: Int, val displayName: String, val username: String)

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
