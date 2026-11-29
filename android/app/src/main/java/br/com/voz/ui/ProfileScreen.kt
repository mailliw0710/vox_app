package br.com.voz.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import br.com.voz.BuildConfig
import br.com.voz.VozApp
import br.com.voz.data.RequestUserDto
import br.com.voz.data.UserDto
import br.com.voz.data.VozApi
import br.com.voz.data.VozApiException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

private const val AVATAR_PX = 320

/**
 * Recorta no centro, reduz e comprime antes de mandar. Uma foto de camera tem
 * varios megas; o servidor aceita no maximo 512 KB, e 320 px sobra para um
 * circulo na tela.
 */
private suspend fun prepareAvatar(context: Context, uri: Uri): ByteArray = withContext(Dispatchers.IO) {
    val source: Bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        // ImageDecoder ja aplica a rotacao do EXIF e deixa reduzir na leitura.
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val shortest = minOf(info.size.width, info.size.height)
            if (shortest > AVATAR_PX * 2) {
                val scale = (AVATAR_PX * 2).toFloat() / shortest
                decoder.setTargetSize((info.size.width * scale).toInt(), (info.size.height * scale).toInt())
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } else {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= AVATAR_PX) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw VozApiException("imagem", "Nao consegui abrir essa imagem.")
    }

    val side = minOf(source.width, source.height)
    val square = Bitmap.createBitmap(source, (source.width - side) / 2, (source.height - side) / 2, side, side)
    val scaled = Bitmap.createScaledBitmap(square, AVATAR_PX, AVATAR_PX, true)
    ByteArrayOutputStream().use { out ->
        scaled.compress(Bitmap.CompressFormat.JPEG, 85, out)
        out.toByteArray()
    }
}

// ------------------------------------------------------------------ perfil

/**
 * Aba de perfil. [onUserChanged] avisa a tela de cima quando a foto muda, para
 * o resto do app (lista, barra de baixo) mostrar a nova na hora.
 */
@Composable
fun ProfileScreen(app: VozApp, onUserChanged: (UserDto) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var me by remember { mutableStateOf<UserDto?>(null) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var changingPassword by remember { mutableStateOf(false) }
    var confirmingLogout by remember { mutableStateOf(false) }
    var showingBlocked by remember { mutableStateOf(false) }

    fun updated(user: UserDto) {
        me = user
        onUserChanged(user)
    }

    LaunchedEffect(Unit) {
        runCatching { app.api.me() }
            .onSuccess { me = it }
            .onFailure { feedback = (it as? VozApiException)?.message ?: "Nao consegui carregar o perfil." }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            runCatching { app.api.uploadAvatar(prepareAvatar(context, uri)) }
                .onSuccess(::updated)
                .onFailure { feedback = (it as? VozApiException)?.message ?: "Nao consegui trocar a foto." }
            busy = false
        }
    }

    ProfileContent(
        user = me,
        busy = busy,
        onPickPhoto = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
        onRemovePhoto = {
            busy = true
            scope.launch {
                runCatching { app.api.deleteAvatar() }
                    .onSuccess(::updated)
                    .onFailure { feedback = (it as? VozApiException)?.message ?: "Nao consegui remover." }
                busy = false
            }
        },
        onChangePassword = { changingPassword = true },
        onLogout = { confirmingLogout = true },
        onBlocked = { showingBlocked = true },
    )

    if (showingBlocked) BlockedDialog(app.api, onDismiss = { showingBlocked = false })

    if (changingPassword) {
        AlertDialog(
            onDismissRequest = { changingPassword = false },
            title = { Text("Trocar senha") },
            text = {
                ChangePasswordForm(
                    api = app.api,
                    onDone = {
                        changingPassword = false
                        feedback = "Senha trocada."
                    },
                )
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { changingPassword = false }) { Text("Cancelar") } },
        )
    }

    if (confirmingLogout) {
        AlertDialog(
            onDismissRequest = { confirmingLogout = false },
            icon = { Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = null) },
            title = { Text("Sair da conta?") },
            text = { Text("Voce deixa de receber chamadas neste aparelho ate entrar de novo.") },
            confirmButton = { Button(onClick = { confirmingLogout = false; app.signOut() }) { Text("Sair") } },
            dismissButton = { TextButton(onClick = { confirmingLogout = false }) { Text("Cancelar") } },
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

/** Parte visual do perfil, sem estado: e o que os testes de tela desenham. */
@Composable
fun ProfileContent(
    user: UserDto?,
    busy: Boolean,
    onPickPhoto: () -> Unit,
    onRemovePhoto: () -> Unit,
    onChangePassword: () -> Unit,
    onLogout: () -> Unit,
    onBlocked: () -> Unit = {},
) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (user == null) {
            Spacer(Modifier.height(80.dp))
            CircularProgressIndicator()
            return@Column
        }

        AvatarEditor(user = user, busy = busy, onPick = onPickPhoto, onRemove = onRemovePhoto)
        Spacer(Modifier.height(16.dp))
        Text(user.displayName, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Text(
            "@${user.username}",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(28.dp))

        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 1.dp,
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
        ) {
            Column {
                SettingsRow(
                    Icons.Outlined.Image,
                    if (user.avatarVersion == null) "Escolher foto" else "Trocar foto",
                    "Aparece para seus contatos e nas chamadas",
                    onClick = onPickPhoto,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 56.dp))
                SettingsRow(Icons.Outlined.Key, "Trocar senha", "Pede a senha atual", onClick = onChangePassword)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 56.dp))
                SettingsRow(Icons.Outlined.Block, "Bloqueados", "Quem nao pode te mandar pedido nem ligar", onClick = onBlocked)
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 56.dp))
                SettingsRow(
                    Icons.AutoMirrored.Outlined.Logout,
                    "Sair",
                    null,
                    tint = MaterialTheme.colorScheme.error,
                    onClick = onLogout,
                )
            }
        }

        Spacer(Modifier.height(24.dp))
        Text(
            "Voz ${BuildConfig.VERSION_NAME}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Foto grande com o botao no canto de baixo, a direita: um X para remover
 * quando ja tem foto, uma camera para escolher quando nao tem. Tocar na foto
 * tambem abre a galeria.
 */
@Composable
private fun AvatarEditor(user: UserDto, busy: Boolean, onPick: () -> Unit, onRemove: () -> Unit) {
    val hasPhoto = user.avatarVersion != null
    Box(Modifier.size(124.dp)) {
        Avatar(
            userId = user.id,
            avatarVersion = user.avatarVersion,
            name = user.displayName,
            size = 124.dp,
            modifier = Modifier.clickable(enabled = !busy, onClick = onPick),
        )
        if (busy) {
            Box(Modifier.matchParentSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        Surface(
            onClick = if (hasPhoto) onRemove else onPick,
            enabled = !busy,
            shape = CircleShape,
            color = if (hasPhoto) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            contentColor = if (hasPhoto) MaterialTheme.colorScheme.onError else MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(38.dp)
                .border(3.dp, MaterialTheme.colorScheme.background, CircleShape),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    if (hasPhoto) Icons.Outlined.Close else Icons.Outlined.PhotoCamera,
                    contentDescription = if (hasPhoto) "Remover foto" else "Escolher foto",
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    tint: Color = MaterialTheme.colorScheme.onSurface,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = { Text(title, color = tint) },
        supportingContent = subtitle?.let { { Text(it) } },
        leadingContent = { Icon(icon, contentDescription = null, tint = tint) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

// ------------------------------------------------------------------ bloqueados

@Composable
private fun BlockedDialog(api: VozApi, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var people by remember { mutableStateOf<List<RequestUserDto>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    suspend fun load() {
        runCatching { api.blocked() }
            .onSuccess { people = it }
            .onFailure { error = (it as? VozApiException)?.message ?: "Nao consegui carregar." }
    }
    LaunchedEffect(Unit) { load() }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Block, contentDescription = null) },
        title = { Text("Bloqueados") },
        text = {
            Column {
                val list = people
                when {
                    error != null -> Notice(error.orEmpty(), NoticeKind.ERROR)
                    list == null -> CircularProgressIndicator()
                    list.isEmpty() -> Text(
                        "Voce nao bloqueou ninguem.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> list.forEach { person ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Avatar(userId = person.id, avatarVersion = person.avatarVersion, name = person.displayName, size = 40.dp)
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(person.displayName, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "@${person.username}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = {
                                scope.launch {
                                    runCatching { api.unblock(person.id) }
                                        .onFailure { error = (it as? VozApiException)?.message ?: "Nao consegui desbloquear." }
                                    load()
                                }
                            }) { Text("Desbloquear") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}

// ------------------------------------------------------------------ senha

/**
 * Primeiro acesso depois que a administracao gerou uma senha provisoria. O app
 * so libera a lista de contatos depois da troca.
 */
@Composable
fun ForcedPasswordChangeScreen(app: VozApp) {
    Column(
        Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(64.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Key, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                }
            }
            Spacer(Modifier.height(18.dp))
            Text("Crie uma senha nova", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(6.dp))
            Text(
                "Voce entrou com uma senha provisoria. Escolha uma senha sua para continuar.",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            ChangePasswordForm(api = app.api, onDone = {})
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = { app.signOut() }) { Text("Sair") }
        }
    }
}

@Composable
private fun ChangePasswordForm(api: VozApi, onDone: () -> Unit) {
    var current by remember { mutableStateOf("") }
    var next by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    Column(Modifier.fillMaxWidth()) {
        PasswordField(value = current, onValueChange = { current = it }, label = "Senha atual")
        Spacer(Modifier.height(10.dp))
        PasswordField(value = next, onValueChange = { next = it }, label = "Senha nova")
        Spacer(Modifier.height(10.dp))
        PasswordField(value = confirm, onValueChange = { confirm = it }, label = "Repita a senha nova")
        error?.let {
            Spacer(Modifier.height(12.dp))
            Notice(it, NoticeKind.ERROR)
        }
        Spacer(Modifier.height(18.dp))
        Button(
            enabled = !busy && current.isNotEmpty() && next.isNotEmpty(),
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.fillMaxWidth().height(52.dp),
            onClick = {
                if (next != confirm) {
                    error = "As duas senhas novas nao sao iguais."
                    return@Button
                }
                busy = true
                error = null
                scope.launch {
                    // Salvar a resposta ja limpa o aviso de senha provisoria na sessao.
                    runCatching { api.changePassword(current, next) }
                        .onSuccess { onDone() }
                        .onFailure { error = (it as? VozApiException)?.message ?: "Nao consegui trocar a senha." }
                    busy = false
                }
            },
        ) { Text("Salvar senha") }
    }
}
