package br.com.voz.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.voz.VozApp
import br.com.voz.data.ContactDto
import br.com.voz.data.ContactRequestDto
import br.com.voz.data.ContactRequestsResponse
import br.com.voz.data.UserDto
import br.com.voz.data.VozApiException
import br.com.voz.net.ConnectionState
import br.com.voz.ui.theme.VozColors
import kotlinx.coroutines.launch

enum class HomeTab(val title: String) { CONTACTS("Contatos"), GROUPS("Grupos"), PROFILE("Perfil") }

@Composable
fun HomeScreen(app: VozApp) {
    val scope = rememberCoroutineScope()
    val callState by app.callManager.state.collectAsStateWithLifecycle()
    val onlineNow by app.callManager.online.collectAsStateWithLifecycle()
    val contactsVersion by app.callManager.contactsVersion.collectAsStateWithLifecycle()
    val contacts = remember { mutableStateListOf<ContactDto>() }
    var requests by remember { mutableStateOf(ContactRequestsResponse()) }
    var removing by remember { mutableStateOf<ContactDto?>(null) }
    var blocking by remember { mutableStateOf<ContactDto?>(null) }
    val selected = remember { mutableStateListOf<Int>() }
    var tab by remember { mutableStateOf(HomeTab.CONTACTS) }
    var query by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var creatingGroup by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var me by remember { mutableStateOf<UserDto?>(null) }
    var loaded by remember { mutableStateOf(false) }

    suspend fun reload() {
        runCatching { app.api.contacts() }
            .onSuccess { contacts.clear(); contacts.addAll(it) }
            .onFailure { feedback = (it as? VozApiException)?.message ?: "Nao consegui carregar os contatos." }
        runCatching { app.api.contactRequests() }.onSuccess { requests = it }
        loaded = true
    }

    fun act(block: suspend () -> Unit) {
        scope.launch {
            runCatching { block() }
                .onFailure { feedback = (it as? VozApiException)?.message ?: "Nao consegui concluir." }
            reload()
        }
    }

    // Voltar para a lista recarrega (alguem pode ter trocado de foto), e o
    // servidor avisa quando chega ou e respondido um pedido de contato.
    LaunchedEffect(tab, contactsVersion) {
        if (tab == HomeTab.CONTACTS || contactsVersion > 0) reload()
        runCatching { app.api.me() }.onSuccess { me = it }
    }

    HomeLayout(
        tab = tab,
        onTab = { tab = it },
        me = me,
        pendingRequests = requests.incoming.size,
        connection = callState.connection,
        message = callState.message,
        onDismissMessage = { app.callManager.dismissMessage() },
        fab = {
            when {
                tab == HomeTab.GROUPS -> ExtendedFloatingActionButton(
                    onClick = { creatingGroup = true },
                    icon = { Icon(Icons.Rounded.Add, contentDescription = null) },
                    text = { Text("Criar grupo") },
                )

                tab == HomeTab.CONTACTS && selected.size >= 2 -> ExtendedFloatingActionButton(
                    onClick = { app.callManager.call(selected.toList(), group = true); selected.clear() },
                    icon = { Icon(Icons.Filled.Call, contentDescription = null) },
                    text = { Text("Ligar para ${selected.size}") },
                    containerColor = MaterialTheme.colorScheme.tertiary,
                    contentColor = MaterialTheme.colorScheme.onTertiary,
                )

                tab == HomeTab.CONTACTS && (contacts.isNotEmpty() || requests.incoming.isNotEmpty()) -> ExtendedFloatingActionButton(
                    onClick = { adding = true },
                    icon = { Icon(Icons.Outlined.PersonAdd, contentDescription = null) },
                    text = { Text("Adicionar") },
                )
            }
        },
    ) {
        when (tab) {
            HomeTab.CONTACTS -> if (loaded) {
                ContactsList(
                    // Com o socket de pe, a presenca ao vivo manda; sem ele, vale a da API.
                    contacts = contacts.map {
                        if (callState.connection == ConnectionState.ONLINE) it.copy(online = it.id in onlineNow) else it
                    },
                    selected = selected,
                    query = query,
                    onQuery = { query = it },
                    onToggle = { id -> if (id in selected) selected.remove(id) else selected.add(id) },
                    onClearSelection = { selected.clear() },
                    onCall = { app.callManager.call(listOf(it), group = false) },
                    onAdd = { adding = true },
                    incoming = requests.incoming,
                    outgoing = requests.outgoing,
                    onAccept = { id -> act { app.api.acceptRequest(id) } },
                    onDecline = { id -> act { app.api.declineRequest(id) } },
                    onCancel = { id -> act { app.api.cancelRequest(id) } },
                    onRemove = { removing = it },
                    onBlock = { blocking = it },
                )
            }

            HomeTab.GROUPS -> GroupsTab(app = app, creating = creatingGroup, onCreatingDone = { creatingGroup = false })
            HomeTab.PROFILE -> ProfileScreen(app = app, onUserChanged = { me = it })
        }
    }

    if (adding) {
        AddContactDialog(
            onDismiss = { adding = false },
            onConfirm = { username ->
                adding = false
                scope.launch {
                    runCatching { app.api.addContact(username) }
                        .onSuccess {
                            feedback = if (it.status == "accepted") {
                                "${it.user.displayName} ja tinha te mandado um pedido. Agora voces sao contatos."
                            } else {
                                "Pedido enviado para ${it.user.displayName}. Quando aceitar, aparece na sua lista."
                            }
                            reload()
                        }
                        .onFailure { feedback = (it as? VozApiException)?.message ?: "Nao consegui adicionar." }
                }
            },
        )
    }

    removing?.let { contact ->
        ConfirmDialog(
            icon = Icons.Outlined.PersonRemove,
            title = "Remover ${contact.displayName}?",
            text = "Voces saem da lista um do outro e nao da mais para ligar. Para voltar, e preciso mandar um pedido de novo.",
            confirm = "Remover",
            onDismiss = { removing = null },
            onConfirm = {
                removing = null
                selected.remove(contact.id)
                act { app.api.removeContact(contact.id) }
            },
        )
    }

    blocking?.let { contact ->
        ConfirmDialog(
            icon = Icons.Outlined.Block,
            title = "Bloquear ${contact.displayName}?",
            text = "A pessoa sai da sua lista e nao consegue mais te mandar pedido nem te ligar. Ela nao e avisada. " +
                "Voce desbloqueia quando quiser, no seu perfil.",
            confirm = "Bloquear",
            onDismiss = { blocking = null },
            onConfirm = {
                blocking = null
                selected.remove(contact.id)
                act { app.api.blockContact(contact.id) }
            },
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

/** Confirmacao de acao que nao volta sozinha, com o botao em vermelho. */
@Composable
fun ConfirmDialog(
    icon: ImageVector,
    title: String,
    text: String,
    confirm: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
            ) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

/** Esqueleto da tela principal: barra de cima, avisos, conteudo e navegacao embaixo. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeLayout(
    tab: HomeTab,
    onTab: (HomeTab) -> Unit,
    me: UserDto?,
    connection: ConnectionState,
    message: String?,
    onDismissMessage: () -> Unit,
    fab: @Composable () -> Unit,
    pendingRequests: Int = 0,
    content: @Composable () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(tab.title, style = MaterialTheme.typography.headlineSmall) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                NavigationBarItem(
                    selected = tab == HomeTab.CONTACTS,
                    onClick = { onTab(HomeTab.CONTACTS) },
                    icon = {
                        // Pedido de contato esperando resposta aparece como numero no icone.
                        BadgedBox(badge = { if (pendingRequests > 0) Badge { Text("$pendingRequests") } }) {
                            Icon(if (tab == HomeTab.CONTACTS) Icons.Filled.People else Icons.Outlined.People, null)
                        }
                    },
                    label = { Text("Contatos") },
                )
                NavigationBarItem(
                    selected = tab == HomeTab.GROUPS,
                    onClick = { onTab(HomeTab.GROUPS) },
                    icon = { Icon(if (tab == HomeTab.GROUPS) Icons.Filled.Groups else Icons.Outlined.Groups, null) },
                    label = { Text("Grupos") },
                )
                NavigationBarItem(
                    selected = tab == HomeTab.PROFILE,
                    onClick = { onTab(HomeTab.PROFILE) },
                    icon = {
                        val user = me
                        if (user != null) {
                            Avatar(
                                userId = user.id,
                                avatarVersion = user.avatarVersion,
                                name = user.displayName,
                                size = 26.dp,
                                online = connection == ConnectionState.ONLINE,
                                modifier = if (tab == HomeTab.PROFILE) {
                                    Modifier.border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                                } else Modifier,
                            )
                        } else {
                            Icon(Icons.Outlined.People, null)
                        }
                    },
                    label = { Text("Perfil") },
                )
            }
        },
        floatingActionButton = fab,
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            ConnectionBanner(connection)
            AnimatedVisibility(message != null) {
                Notice(
                    message.orEmpty(),
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .clickable(onClick = onDismissMessage),
                )
            }
            content()
        }
    }
}

@Composable
private fun ConnectionBanner(state: ConnectionState) {
    AnimatedVisibility(state != ConnectionState.ONLINE) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp)
                .background(MaterialTheme.colorScheme.errorContainer, CircleShape)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                Icons.Outlined.WifiOff,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                if (state == ConnectionState.CONNECTING) "Conectando ao servidor..." else "Sem conexao com o servidor",
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

// ------------------------------------------------------------------ contatos

@Composable
fun ContactsList(
    contacts: List<ContactDto>,
    selected: List<Int>,
    query: String,
    onQuery: (String) -> Unit,
    onToggle: (Int) -> Unit,
    onClearSelection: () -> Unit,
    onCall: (Int) -> Unit,
    onAdd: () -> Unit,
    incoming: List<ContactRequestDto> = emptyList(),
    outgoing: List<ContactRequestDto> = emptyList(),
    onAccept: (Int) -> Unit = {},
    onDecline: (Int) -> Unit = {},
    onCancel: (Int) -> Unit = {},
    onRemove: (ContactDto) -> Unit = {},
    onBlock: (ContactDto) -> Unit = {},
) {
    if (contacts.isEmpty() && incoming.isEmpty() && outgoing.isEmpty()) {
        EmptyState(
            icon = Icons.Outlined.People,
            title = "Nenhum contato ainda",
            text = "Adicione alguem pelo usuario. A pessoa recebe um pedido e, quando aceitar, voces aparecem um na lista do outro.",
        ) {
            Button(onClick = onAdd, shape = MaterialTheme.shapes.medium) {
                Icon(Icons.Outlined.PersonAdd, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Adicionar contato")
            }
        }
        return
    }

    val needle = query.trim().lowercase()
    // Quem esta online vem primeiro; dentro de cada parte, a ordem alfabetica da API.
    val shown = (if (needle.isEmpty()) contacts else contacts.filter {
        it.displayName.lowercase().contains(needle) || it.username.lowercase().contains(needle)
    }).sortedByDescending { it.online && !it.disabled }
    val onlineCount = contacts.count { it.online && !it.disabled }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        if (incoming.isNotEmpty()) {
            item { SectionTitle("Pedidos recebidos", incoming.size) }
            items(incoming, key = { "in-${it.id}" }) { req ->
                RequestRow(req, subtitle = null) {
                    IconButton(onClick = { onDecline(req.id) }) {
                        Icon(Icons.Outlined.Close, contentDescription = "Recusar pedido de ${req.user.displayName}")
                    }
                    Button(onClick = { onAccept(req.id) }, shape = MaterialTheme.shapes.medium) { Text("Aceitar") }
                }
            }
        }
        if (outgoing.isNotEmpty()) {
            item { SectionTitle("Pedidos enviados", outgoing.size) }
            items(outgoing, key = { "out-${it.id}" }) { req ->
                RequestRow(req, subtitle = "aguardando resposta") {
                    TextButton(onClick = { onCancel(req.id) }) { Text("Cancelar") }
                }
            }
        }
        if (contacts.isEmpty()) return@LazyColumn
        if (incoming.isNotEmpty() || outgoing.isNotEmpty()) item { SectionTitle("Contatos", contacts.size) }
        item {
            TextField(
                value = query,
                onValueChange = onQuery,
                placeholder = { Text("Buscar contato") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = if (query.isNotEmpty()) {
                    { IconButton(onClick = { onQuery("") }) { Icon(Icons.Outlined.Close, "Limpar busca") } }
                } else null,
                singleLine = true,
                shape = CircleShape,
                colors = TextFieldDefaults.colors(
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                ),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        item {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (selected.isEmpty()) "$onlineCount online agora · toque em varias para ligar em grupo"
                    else "${selected.size} selecionada(s)",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                if (selected.isNotEmpty()) TextButton(onClick = onClearSelection) { Text("Limpar") }
            }
        }
        items(shown, key = { it.id }) { contact ->
            ContactRow(
                contact = contact,
                checked = contact.id in selected,
                onToggle = { onToggle(contact.id) },
                onCall = { onCall(contact.id) },
                onRemove = { onRemove(contact) },
                onBlock = { onBlock(contact) },
            )
        }
        if (shown.isEmpty()) {
            item {
                Text(
                    "Ninguem com \"$query\" na sua lista.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(24.dp),
                )
            }
        }
    }
}

@Composable
private fun ContactRow(
    contact: ContactDto,
    checked: Boolean,
    onToggle: () -> Unit,
    onCall: () -> Unit,
    onRemove: () -> Unit,
    onBlock: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Surface(
        onClick = onToggle,
        shape = MaterialTheme.shapes.large,
        color = if (checked) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
    ) {
        Row(Modifier.padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Box {
                Avatar(
                    userId = contact.id,
                    avatarVersion = contact.avatarVersion,
                    name = contact.displayName,
                    size = 48.dp,
                    online = if (contact.disabled) null else contact.online,
                )
                // A marca de selecao fica em cima: embaixo e a bolinha de presenca.
                if (checked) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .size(20.dp)
                            .border(2.dp, MaterialTheme.colorScheme.primaryContainer, CircleShape)
                            .background(MaterialTheme.colorScheme.primary, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Filled.Check, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(13.dp))
                    }
                }
            }
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(
                    contact.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (contact.disabled) {
                    Text(
                        "acesso desativado",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                    )
                } else {
                    Text(
                        "@${contact.username}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (!contact.disabled) {
                FilledTonalIconButton(onClick = onCall, modifier = Modifier.size(44.dp)) {
                    Icon(Icons.Filled.Call, contentDescription = "Ligar para ${contact.displayName}")
                }
            }
            // Menu de cada contato: remover da lista ou bloquear.
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        Icons.Filled.MoreVert,
                        contentDescription = "Mais opcoes para ${contact.displayName}",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Remover contato") },
                        leadingIcon = { Icon(Icons.Outlined.PersonRemove, contentDescription = null) },
                        onClick = { menuOpen = false; onRemove() },
                    )
                    DropdownMenuItem(
                        text = { Text("Bloquear", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = { Icon(Icons.Outlined.Block, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { menuOpen = false; onBlock() },
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String, count: Int) {
    Text(
        "$title · $count",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 4.dp),
    )
}

/** Linha de pedido de contato: foto, nome e os botoes de responder ou cancelar. */
@Composable
private fun RequestRow(req: ContactRequestDto, subtitle: String?, actions: @Composable () -> Unit) {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(userId = req.user.id, avatarVersion = req.user.avatarVersion, name = req.user.displayName, size = 44.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    req.user.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "@${req.user.username}" + (subtitle?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) { actions() }
        }
    }
}

@Composable
private fun AddContactDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var username by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.PersonAdd, contentDescription = null) },
        title = { Text("Adicionar contato") },
        text = {
            Column {
                Text(
                    "Digite o usuario da pessoa. Ela recebe um pedido e precisa aceitar para voces virarem contatos.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it.trim() },
                    label = { Text("Usuario") },
                    prefix = { Text("@") },
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                )
            }
        },
        confirmButton = {
            Button(enabled = username.isNotBlank(), onClick = { onConfirm(username) }) { Text("Enviar pedido") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
