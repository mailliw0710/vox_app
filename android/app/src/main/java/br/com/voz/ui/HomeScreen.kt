package br.com.voz.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.voz.VozApp
import br.com.voz.data.ContactDto
import br.com.voz.data.VozApiException
import br.com.voz.net.ConnectionState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(app: VozApp) {
    val scope = rememberCoroutineScope()
    val callState by app.callManager.state.collectAsStateWithLifecycle()
    val contacts = remember { mutableStateListOf<ContactDto>() }
    val selected = remember { mutableStateListOf<Int>() }
    var adding by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }

    suspend fun reload() {
        runCatching { app.api.contacts() }
            .onSuccess { contacts.clear(); contacts.addAll(it) }
            .onFailure { feedback = (it as? VozApiException)?.message ?: "Nao consegui carregar os contatos." }
    }

    LaunchedEffect(Unit) { reload() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Contatos") },
                actions = {
                    TextButton(onClick = { scope.launch { app.api.logout() } }) { Text("Sair") }
                },
            )
        },
        floatingActionButton = {
            if (selected.size >= 2) {
                ExtendedFloatingActionButton(
                    onClick = { app.callManager.call(selected.toList(), group = true); selected.clear() },
                    icon = { Icon(Icons.Filled.Call, contentDescription = null) },
                    text = { Text("Ligar para ${selected.size}") },
                )
            } else {
                FloatingActionButton(onClick = { adding = true }) {
                    Icon(Icons.Filled.Add, contentDescription = "Adicionar contato")
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {

            ConnectionBanner(callState.connection)

            callState.message?.let { message ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                        .clickable { app.callManager.dismissMessage() }
                        .padding(14.dp)
                ) { Text(message) }
            }

            if (contacts.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        "Sua lista esta vazia. Adicione alguem pelo usuario para poder ligar.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(32.dp),
                    )
                }
            } else {
                LazyColumn(Modifier.fillMaxSize()) {
                    items(contacts, key = { it.id }) { contact ->
                        ContactRow(
                            contact = contact,
                            checked = contact.id in selected,
                            onToggle = { if (contact.id in selected) selected.remove(contact.id) else selected.add(contact.id) },
                            onCall = { app.callManager.call(listOf(contact.id), group = false) },
                        )
                        HorizontalDivider()
                    }
                }
            }
        }
    }

    if (adding) {
        AddContactDialog(
            onDismiss = { adding = false },
            onConfirm = { username ->
                adding = false
                scope.launch {
                    runCatching { app.api.addContact(username) }
                        .onSuccess { reload() }
                        .onFailure { feedback = (it as? VozApiException)?.message ?: "Nao consegui adicionar." }
                }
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

@Composable
private fun ConnectionBanner(state: ConnectionState) {
    if (state == ConnectionState.ONLINE) return
    val text = if (state == ConnectionState.CONNECTING) "Reconectando" else "Sem conexao com o servidor"
    Box(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFFB54708))
            .padding(10.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, color = Color.White, style = MaterialTheme.typography.bodySmall) }
}

@Composable
private fun ContactRow(
    contact: ContactDto,
    checked: Boolean,
    onToggle: () -> Unit,
    onCall: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
        Spacer(Modifier.height(0.dp))
        Column(Modifier.weight(1f).padding(start = 6.dp)) {
            Text(contact.displayName, fontWeight = FontWeight.Medium)
            Text(
                if (contact.disabled) "acesso desativado" else contact.username,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!contact.disabled) {
            IconButton(onClick = onCall) {
                Icon(Icons.Filled.Call, contentDescription = "Ligar para ${contact.displayName}")
            }
        }
    }
}

@Composable
private fun AddContactDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var username by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Adicionar contato") },
        text = {
            Column {
                Text(
                    "Digite o usuario da pessoa. Ela precisa ter entrado no app com o convite dela.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it.trim() },
                    label = { Text("Usuario") },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            Button(onClick = { if (username.isNotBlank()) onConfirm(username) }) { Text("Adicionar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
