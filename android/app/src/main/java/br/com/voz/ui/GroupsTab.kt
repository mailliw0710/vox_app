package br.com.voz.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.voz.VozApp
import br.com.voz.call.CallPhase
import br.com.voz.data.GroupDto
import br.com.voz.data.VozApiException
import kotlinx.coroutines.launch

/**
 * Grupos sao salas de voz abertas: todo mundo ve a lista e entra quando quiser,
 * sem precisar que alguem ligue. A lista recarrega sozinha quando o servidor
 * avisa que algo mudou (grupo criado, apagado, gente entrando ou saindo).
 */
@Composable
fun GroupsTab(app: VozApp, creating: Boolean, onCreatingDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val groups = remember { mutableStateListOf<GroupDto>() }
    var loaded by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<GroupDto?>(null) }
    // Sala com senha em que a pessoa tocou para entrar: abre o pedido de senha.
    var joiningProtected by remember { mutableStateOf<GroupDto?>(null) }
    // Grupo cuja senha quem criou ou a administracao esta definindo.
    var managingPassword by remember { mutableStateOf<GroupDto?>(null) }
    val version by app.callManager.groupsVersion.collectAsStateWithLifecycle()
    val callState by app.callManager.state.collectAsStateWithLifecycle()

    suspend fun reload() {
        runCatching { app.api.groups() }
            .onSuccess { groups.clear(); groups.addAll(it) }
            .onFailure { feedback = (it as? VozApiException)?.message ?: "Nao consegui carregar os grupos." }
        loaded = true
    }

    // Recarrega ao abrir a aba, a cada aviso do servidor e quando a pessoa
    // entra ou sai de uma chamada.
    LaunchedEffect(version, callState.phase) { reload() }

    if (loaded) {
        GroupsList(
            groups = groups,
            activeGroupId = callState.call?.groupId?.takeIf { callState.phase == CallPhase.ACTIVE },
            onJoin = { group ->
                // Sala com senha pede a senha, menos para quem a gerencia, que
                // entra direto (o servidor libera o criador e a administracao).
                if (group.hasPassword && !group.canSetPassword) joiningProtected = group
                else app.callManager.joinGroup(group.id)
            },
            onDelete = { deleting = it },
            onManagePassword = { managingPassword = it },
        )
    }

    joiningProtected?.let { group ->
        JoinPasswordDialog(
            groupName = group.name,
            onDismiss = { joiningProtected = null },
            onConfirm = { password ->
                app.callManager.joinGroup(group.id, password)
                joiningProtected = null
            },
        )
    }

    managingPassword?.let { group ->
        GroupPasswordDialog(
            group = group,
            onDismiss = { managingPassword = null },
            onSave = { password ->
                managingPassword = null
                scope.launch {
                    runCatching { app.api.setGroupPassword(group.id, password) }
                        .onSuccess { reload() }
                        .onFailure { feedback = (it as? VozApiException)?.message ?: "Nao consegui salvar a senha." }
                }
            },
        )
    }

    if (creating) {
        CreateGroupDialog(
            onDismiss = onCreatingDone,
            onConfirm = { name ->
                scope.launch {
                    runCatching { app.api.createGroup(name) }
                        .onSuccess { onCreatingDone(); reload() }
                        .onFailure { feedback = (it as? VozApiException)?.message ?: "Nao consegui criar o grupo." }
                }
            },
        )
    }

    deleting?.let { group ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            icon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null) },
            title = { Text("Apagar ${group.name}?") },
            text = {
                Text(
                    if (group.live != null) "Tem ${group.live.count} pessoa(s) na sala agora. Todo mundo cai na hora."
                    else "O grupo some da lista de todo mundo."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        deleting = null
                        scope.launch {
                            runCatching { app.api.deleteGroup(group.id) }
                                .onSuccess { reload() }
                                .onFailure { feedback = (it as? VozApiException)?.message ?: "Nao consegui apagar." }
                        }
                    },
                ) { Text("Apagar") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancelar") } },
        )
    }

    feedback?.let { message ->
        AlertDialog(
            onDismissRequest = { feedback = null },
            confirmButton = { TextButton(onClick = { feedback = null }) { Text("Fechar") } },
            text = { Text(message) },
        )
    }
}

/** Lista de grupos sem estado: e o que os testes de tela desenham. */
@Composable
fun GroupsList(
    groups: List<GroupDto>,
    activeGroupId: Int?,
    onJoin: (GroupDto) -> Unit,
    onDelete: (GroupDto) -> Unit,
    onManagePassword: (GroupDto) -> Unit = {},
) {
    if (groups.isEmpty()) {
        EmptyState(
            icon = Icons.Outlined.Groups,
            title = "Nenhum grupo ainda",
            text = "Crie um grupo e ele aparece para todo mundo. Qualquer pessoa entra na sala de voz quando quiser.",
        )
        return
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(groups, key = { it.id }) { group ->
            GroupCard(
                group = group,
                inside = group.id == activeGroupId,
                onJoin = { onJoin(group) },
                onDelete = { onDelete(group) },
                onManagePassword = { onManagePassword(group) },
            )
        }
    }
}

@Composable
private fun GroupCard(
    group: GroupDto,
    inside: Boolean,
    onJoin: () -> Unit,
    onDelete: () -> Unit,
    onManagePassword: () -> Unit,
) {
    val live = group.live?.takeIf { it.count > 0 }
    val subtitle = (group.createdBy?.let { "criado por ${it.displayName}" } ?: "grupo aberto") +
        if (group.hasPassword) " · com senha" else ""
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GroupBadge(group.name, live != null)
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    Text(
                        group.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (group.canSetPassword) {
                    IconButton(onClick = onManagePassword) {
                        Icon(
                            if (group.hasPassword) Icons.Outlined.Lock else Icons.Outlined.LockOpen,
                            contentDescription = if (group.hasPassword) "Mudar a senha de ${group.name}"
                            else "Proteger ${group.name} com senha",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (group.canDelete) {
                    IconButton(onClick = onDelete) {
                        Icon(
                            Icons.Outlined.DeleteOutline,
                            contentDescription = "Apagar ${group.name}",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (live != null) {
                    AvatarStack(live.participants.map { Triple(it.userId, it.avatarVersion, it.displayName) })
                    Spacer(Modifier.width(10.dp))
                    LivePill("${live.count} na sala")
                } else {
                    Text(
                        "Sala vazia",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (live != null && !inside) {
                    Button(onClick = onJoin, shape = MaterialTheme.shapes.medium) {
                        Icon(Icons.Filled.Headset, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Entrar")
                    }
                } else {
                    FilledTonalButton(onClick = onJoin, enabled = !inside, shape = MaterialTheme.shapes.medium) {
                        Icon(Icons.Filled.Headset, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (inside) "Voce esta aqui" else "Entrar")
                    }
                }
            }
        }
    }
}

/** Quadrado com as iniciais do grupo; fica verde quando tem gente falando. */
@Composable
private fun GroupBadge(name: String, live: Boolean) {
    Box(
        Modifier
            .size(48.dp)
            .background(
                if (live) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.primaryContainer,
                RoundedCornerShape(14.dp),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            initials(name),
            color = if (live) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onPrimaryContainer,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

@Composable
private fun CreateGroupDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Groups, contentDescription = null) },
        title = { Text("Criar grupo") },
        text = {
            Column {
                Text(
                    "Todo mundo vai ver o grupo e poder entrar na sala de voz. So voce e a administracao podem apagar.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { if (it.length <= 40) name = it },
                    label = { Text("Nome do grupo") },
                    supportingText = { Text("${name.length}/40") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                )
            }
        },
        confirmButton = {
            Button(enabled = name.isNotBlank(), onClick = { onConfirm(name) }) { Text("Criar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

/** Pede a senha de uma sala protegida na hora de entrar. */
@Composable
private fun JoinPasswordDialog(groupName: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
        title = { Text("Entrar em $groupName") },
        text = {
            Column {
                Text(
                    "Esta sala tem senha. Peca a senha para quem cuida do grupo.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Senha da sala") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    shape = MaterialTheme.shapes.medium,
                )
            }
        },
        confirmButton = {
            Button(enabled = password.isNotBlank(), onClick = { onConfirm(password) }) { Text("Entrar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

/**
 * Quem criou o grupo ou a administracao define, troca ou tira a senha da sala.
 * Senha vazia deixa a sala aberta de novo.
 */
@Composable
private fun GroupPasswordDialog(group: GroupDto, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
        title = { Text(if (group.hasPassword) "Senha de ${group.name}" else "Proteger ${group.name}") },
        text = {
            Column {
                Text(
                    if (group.hasPassword)
                        "Esta sala ja tem senha. Digite uma nova para trocar, ou remova para deixar a sala aberta."
                    else
                        "Defina uma senha: so quem souber entra na sala. Voce e a administracao sempre entram.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = password,
                    onValueChange = { if (it.length <= 64) password = it },
                    label = { Text(if (group.hasPassword) "Nova senha" else "Senha") },
                    supportingText = { Text("4 a 64 caracteres") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    shape = MaterialTheme.shapes.medium,
                )
                if (group.hasPassword) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(
                        onClick = { onSave("") },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text("Remover senha") }
                }
            }
        },
        confirmButton = {
            Button(enabled = password.length >= 4, onClick = { onSave(password) }) {
                Text(if (group.hasPassword) "Trocar" else "Proteger")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
