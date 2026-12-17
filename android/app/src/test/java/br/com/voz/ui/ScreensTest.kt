package br.com.voz.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import br.com.voz.call.CallPhase
import br.com.voz.call.CallUiState
import br.com.voz.data.CallDto
import br.com.voz.data.CallerDto
import br.com.voz.data.ContactDto
import br.com.voz.data.GroupCreatorDto
import br.com.voz.data.GroupDto
import br.com.voz.data.GroupLiveDto
import br.com.voz.data.GroupMemberDto
import br.com.voz.data.ParticipantDto
import br.com.voz.data.Session
import br.com.voz.data.UserDto
import br.com.voz.data.VozApi
import br.com.voz.net.ConnectionState
import br.com.voz.ui.theme.VozTheme
import org.junit.Rule
import org.junit.Test

/**
 * Desenha as telas em imagem, sem aparelho nem servidor. Serve para conferir
 * o visual antes de gerar o APK: gradle recordPaparazziDebug grava as imagens
 * em app/src/test/snapshots/images.
 */
class ScreensTest {

    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_6, theme = "android:Theme.Material.Light.NoActionBar")

    private fun shot(name: String, dark: Boolean = false, content: @Composable () -> Unit) =
        paparazzi.snapshot(name) { VozTheme(dark = dark) { Surface { content() } } }

    private val me = UserDto(id = 1, username = "maria", displayName = "Maria Souza")

    private val contacts = listOf(
        ContactDto(2, "joao", "Joao Pereira", online = true),
        ContactDto(3, "ana", "Ana Lima"),
        ContactDto(4, "carlos", "Carlos Eduardo", online = true),
        ContactDto(5, "bia", "Beatriz Rocha"),
        ContactDto(6, "rafa", "Rafael Costa", disabled = true),
        ContactDto(7, "lu", "Luiza Martins"),
    )

    private val groups = listOf(
        GroupDto(
            id = 1, name = "Familia Silva", createdAt = "", canDelete = true,
            createdBy = GroupCreatorDto(1, "Maria Souza"),
            live = GroupLiveDto("c1", 6, listOf(2, 3, 4, 5, 7, 8).map { GroupMemberDto(it, contacts.getOrNull(it - 2)?.displayName ?: "Pessoa $it") }),
        ),
        GroupDto(id = 2, name = "Trabalho", createdAt = "", createdBy = GroupCreatorDto(3, "Ana Lima")),
        GroupDto(
            id = 3, name = "Futebol de quinta", createdAt = "",
            createdBy = GroupCreatorDto(4, "Carlos Eduardo"),
            live = GroupLiveDto("c3", 2, listOf(GroupMemberDto(4, "Carlos Eduardo"), GroupMemberDto(5, "Beatriz Rocha"))),
        ),
        GroupDto(
            id = 4, name = "Diretoria", createdAt = "", canDelete = true, canSetPassword = true, hasPassword = true,
            createdBy = GroupCreatorDto(1, "Maria Souza"),
        ),
    )

    private fun api() = VozApi(Session(paparazzi.context))

    @Test fun entrar() = shot("entrar") {
        AuthScreen(api(), { br.com.voz.data.DevicePayload() }, null, "maria", {}, {})
    }

    @Test fun cadastro() = shot("cadastro") {
        AuthScreen(api(), { br.com.voz.data.DevicePayload() }, null, null, {}, {})
    }

    @Test fun contatos() = shot("contatos") {
        HomeLayout(
            tab = HomeTab.CONTACTS, onTab = {}, me = me, connection = ConnectionState.ONLINE,
            message = null, onDismissMessage = {},
            fab = {
                ExtendedFloatingActionButton(onClick = {}, icon = { Icon(Icons.Outlined.PersonAdd, null) }, text = { Text("Adicionar") })
            },
        ) {
            ContactsList(contacts, selected = emptyList(), query = "", onQuery = {}, onToggle = {}, onClearSelection = {}, onCall = {}, onAdd = {})
        }
    }

    @Test fun contatosSelecionadosEscuro() = shot("contatos_escuro", dark = true) {
        HomeLayout(
            tab = HomeTab.CONTACTS, onTab = {}, me = me, connection = ConnectionState.CONNECTING,
            message = null, onDismissMessage = {}, fab = {},
        ) {
            ContactsList(contacts, selected = listOf(3, 4), query = "", onQuery = {}, onToggle = {}, onClearSelection = {}, onCall = {}, onAdd = {})
        }
    }

    @Test fun contatosComPedidos() = shot("contatos_pedidos") {
        HomeLayout(HomeTab.CONTACTS, {}, me, ConnectionState.ONLINE, null, {}, {}, pendingRequests = 2) {
            ContactsList(
                contacts.take(3), emptyList(), "", {}, {}, {}, {}, {},
                incoming = listOf(
                    br.com.voz.data.ContactRequestDto(1, "", br.com.voz.data.RequestUserDto(20, "pedro", "Pedro Alves")),
                    br.com.voz.data.ContactRequestDto(2, "", br.com.voz.data.RequestUserDto(21, "julia", "Julia Nunes")),
                ),
                outgoing = listOf(
                    br.com.voz.data.ContactRequestDto(3, "", br.com.voz.data.RequestUserDto(22, "marcos", "Marcos Dias")),
                ),
            )
        }
    }

    @Test fun bloquearContato() = shot("bloquear") {
        ConfirmDialog(
            icon = androidx.compose.material.icons.Icons.Outlined.Block,
            title = "Bloquear Ana Lima?",
            text = "A pessoa sai da sua lista e nao consegue mais te mandar pedido nem te ligar. Ela nao e avisada. " +
                "Voce desbloqueia quando quiser, no seu perfil.",
            confirm = "Bloquear",
            onDismiss = {},
            onConfirm = {},
        )
    }

    @Test fun contatosVazio() = shot("contatos_vazio") {
        HomeLayout(HomeTab.CONTACTS, {}, me, ConnectionState.ONLINE, null, {}, {}) {
            ContactsList(emptyList(), emptyList(), "", {}, {}, {}, {}, {})
        }
    }

    @Test fun grupos() = shot("grupos") {
        HomeLayout(HomeTab.GROUPS, {}, me, ConnectionState.ONLINE, null, {}, {}) {
            GroupsList(groups, activeGroupId = null, onJoin = {}, onDelete = {})
        }
    }

    @Test fun gruposEscuro() = shot("grupos_escuro", dark = true) {
        HomeLayout(HomeTab.GROUPS, {}, me, ConnectionState.ONLINE, null, {}, {}) {
            GroupsList(groups, activeGroupId = 3, onJoin = {}, onDelete = {})
        }
    }

    @Test fun perfilComFoto() = shot("perfil") {
        HomeLayout(HomeTab.PROFILE, {}, me, ConnectionState.ONLINE, null, {}, {}) {
            ProfileContent(me.copy(avatarVersion = 1), busy = false, {}, {}, {}, {})
        }
    }

    @Test fun perfilSemFoto() = shot("perfil_sem_foto", dark = true) {
        HomeLayout(HomeTab.PROFILE, {}, me, ConnectionState.ONLINE, null, {}, {}) {
            ProfileContent(me, busy = false, {}, {}, {}, {})
        }
    }

    @Test fun chamadaRecebida() = shot("chamada_recebida") {
        IncomingCallContent("Joao Pereira", callerId = 2, callerAvatarVersion = null, isGroup = false, onAnswer = {}, onReject = {})
    }

    @Test fun chamadaIndividual() = shot("chamada_individual") {
        OngoingCallContent(
            state = CallUiState(
                phase = CallPhase.ACTIVE,
                mediaConnected = true,
                selfId = 1,
                call = CallDto(
                    id = "x", kind = "direct", state = "answered", initiatorId = 1, createdAt = "",
                    participants = listOf(
                        ParticipantDto(1, "maria", "Maria Souza", "joined"),
                        ParticipantDto(2, "joao", "Joao Pereira", "joined", muted = true),
                    ),
                ),
                caller = CallerDto(2, "Joao Pereira", "joao"),
            ),
            onToggleMic = {}, onToggleSpeaker = {}, onHangup = {},
        )
    }

    @Test fun chamadaGrupo() = shot("chamada_grupo") {
        val people = listOf(
            "Maria Souza", "Joao Pereira", "Ana Lima", "Carlos Eduardo", "Beatriz Rocha",
            "Luiza Martins", "Pedro Alves", "Julia Nunes", "Marcos Dias", "Paula Reis", "Tiago Melo",
        ).mapIndexed { i, name ->
            ParticipantDto(i + 1, "u$i", name, if (i >= 9) "ringing" else "joined", muted = i == 3 || i == 6)
        }
        OngoingCallContent(
            state = CallUiState(
                phase = CallPhase.ACTIVE,
                mediaConnected = true,
                selfId = 1,
                micMuted = true,
                speakingIds = setOf(3, 5),
                call = CallDto(id = "g", kind = "room", state = "answered", initiatorId = 1, topic = "Familia Silva", createdAt = "", participants = people),
            ),
            onToggleMic = {}, onToggleSpeaker = {}, onHangup = {},
        )
    }
}
