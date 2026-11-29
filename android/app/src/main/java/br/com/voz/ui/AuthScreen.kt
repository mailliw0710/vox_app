package br.com.voz.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.Badge
import androidx.compose.material.icons.outlined.ConfirmationNumber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import br.com.voz.data.DevicePayload
import br.com.voz.data.VozApi
import br.com.voz.data.VozApiException
import kotlinx.coroutines.launch

/**
 * Entrada no app. Quem chega pela primeira vez usa o codigo individual que
 * recebeu junto com o link. Cada codigo serve uma vez so, entao a conta nasce
 * amarrada a pessoa que foi convidada.
 *
 * Criar a conta nao entra direto: a pessoa volta para esta tela e faz login.
 * E o login que salva a sessao, liga o socket e registra o aparelho.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthScreen(
    api: VozApi,
    devicePayload: () -> DevicePayload,
    notice: String?,
    lastUsername: String?,
    onNoticeShown: () -> Unit,
    onAuthenticated: () -> Unit,
) {
    // Aparelho onde alguem ja entrou abre no login, com o usuario preenchido.
    // Cadastro so aparece de cara na primeira vez.
    var isSignup by remember(lastUsername) { mutableStateOf(lastUsername == null) }
    var invite by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var username by remember(lastUsername) { mutableStateOf(lastUsername.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var info by remember { mutableStateOf<String?>(null) }
    var forgotOpen by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // Sessao que caiu (senha redefinida, acesso desativado) chega aqui como recado.
    LaunchedEffect(notice) {
        if (notice != null) {
            isSignup = false
            info = notice
            onNoticeShown()
        }
    }

    fun submit() {
        if (busy) return
        busy = true
        error = null
        info = null
        scope.launch {
            try {
                if (isSignup) {
                    api.signup(invite, username, name.ifBlank { username }, password)
                    isSignup = false
                    password = ""
                    invite = ""
                    info = "Conta criada. Agora entre com seu usuario e senha."
                } else {
                    api.login(username, password, devicePayload())
                    onAuthenticated()
                }
            } catch (e: VozApiException) {
                error = e.message
            } finally {
                busy = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            BrandMark(size = 64.dp)
            Spacer(Modifier.height(20.dp))
            Text(
                if (isSignup) "Criar sua conta" else "Bem-vindo de volta",
                style = MaterialTheme.typography.headlineMedium,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (isSignup) "Use o codigo de convite que voce recebeu." else "Entre com seu usuario e senha.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(28.dp))

            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !isSignup,
                    onClick = { isSignup = false; error = null; info = null },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                ) { Text("Entrar") }
                SegmentedButton(
                    selected = isSignup,
                    onClick = { isSignup = true; error = null; info = null },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                ) { Text("Tenho convite") }
            }
            Spacer(Modifier.height(20.dp))

            info?.let {
                Notice(it)
                Spacer(Modifier.height(14.dp))
            }

            AnimatedVisibility(isSignup) {
                Column {
                    Field(
                        value = invite,
                        onValueChange = { invite = it.uppercase() },
                        label = "Codigo de convite",
                        placeholder = "XXXX-XXXX",
                        icon = Icons.Outlined.ConfirmationNumber,
                        capitalization = KeyboardCapitalization.Characters,
                    )
                    Spacer(Modifier.height(12.dp))
                    Field(
                        value = name,
                        onValueChange = { name = it },
                        label = "Seu nome",
                        icon = Icons.Outlined.Badge,
                        capitalization = KeyboardCapitalization.Words,
                    )
                    Spacer(Modifier.height(12.dp))
                }
            }

            Field(
                value = username,
                onValueChange = { username = it.trim() },
                label = "Usuario",
                icon = Icons.Outlined.AlternateEmail,
            )
            Spacer(Modifier.height(12.dp))
            PasswordField(value = password, onValueChange = { password = it }, label = "Senha")

            error?.let {
                Spacer(Modifier.height(14.dp))
                Notice(it, NoticeKind.ERROR)
            }

            Spacer(Modifier.height(22.dp))
            Button(
                onClick = ::submit,
                enabled = !busy,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.5.dp,
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                } else {
                    Text(if (isSignup) "Criar minha conta" else "Entrar", style = MaterialTheme.typography.titleMedium)
                }
            }

            if (!isSignup) {
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { forgotOpen = true; error = null }) { Text("Esqueci minha senha") }
            }
        }
    }

    if (forgotOpen) {
        ForgotPasswordDialog(
            api = api,
            initialUsername = username,
            onDismiss = { forgotOpen = false },
            onSent = {
                forgotOpen = false
                info = "Pedido enviado. A administracao vai te passar uma senha provisoria."
            },
        )
    }
}

@Composable
private fun Field(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    icon: ImageVector,
    placeholder: String? = null,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.None,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        leadingIcon = { Icon(icon, contentDescription = null) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = capitalization),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    )
}

/**
 * Nao existe e-mail no cadastro, entao a senha nova vem da administracao:
 * o pedido aparece no painel, ela gera uma senha provisoria e passa para a
 * pessoa. No primeiro acesso com essa senha o app pede uma senha nova.
 */
@Composable
private fun ForgotPasswordDialog(
    api: VozApi,
    initialUsername: String,
    onDismiss: () -> Unit,
    onSent: () -> Unit,
) {
    var username by remember { mutableStateOf(initialUsername) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Esqueci minha senha") },
        text = {
            Column {
                Text(
                    "Digite seu usuario. A administracao recebe o pedido e te passa uma senha provisoria.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                Field(
                    value = username,
                    onValueChange = { username = it.trim() },
                    label = "Usuario",
                    icon = Icons.Outlined.AlternateEmail,
                )
                error?.let {
                    Spacer(Modifier.height(10.dp))
                    Notice(it, NoticeKind.ERROR)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && username.isNotBlank(),
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        runCatching { api.forgotPassword(username) }
                            .onSuccess { onSent() }
                            .onFailure { error = (it as? VozApiException)?.message ?: "Nao consegui enviar." }
                        busy = false
                    }
                },
            ) { Text("Pedir senha nova") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
