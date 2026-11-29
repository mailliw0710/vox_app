package br.com.voz.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import br.com.voz.ui.theme.LocalVozApi
import br.com.voz.ui.theme.VozColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// ------------------------------------------------------------------ foto

/**
 * Cache em memoria por usuario e versao. A versao muda quando a pessoa troca
 * a foto, entao nunca aparece foto velha e nunca se baixa a mesma duas vezes.
 */
private object AvatarCache {
    private val images = LruCache<String, ImageBitmap>(96)
    fun get(key: String): ImageBitmap? = images.get(key)
    fun put(key: String, image: ImageBitmap) { images.put(key, image) }
}

// Cor de fundo das iniciais, estavel por pessoa: ajuda a reconhecer sem foto.
private val InitialsPalette = listOf(
    Color(0xFF2563EB), Color(0xFF7C3AED), Color(0xFFDB2777), Color(0xFFEA580C),
    Color(0xFF0D9488), Color(0xFF16A34A), Color(0xFF0891B2), Color(0xFF9333EA),
)

fun initials(name: String): String =
    name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.take(2)
        .joinToString("") { it.first().uppercase() }
        .ifEmpty { "?" }

/**
 * Foto da pessoa, ou as iniciais quando ela nao escolheu foto.
 *
 * O estado da imagem e amarrado a versao: trocar a foto muda a versao, a
 * imagem volta a vazio e a nova e baixada. Antes o estado sobrevivia a troca,
 * a imagem antiga contava como "ja tenho", e a foto nova nunca aparecia.
 */
@Composable
fun Avatar(
    userId: Int,
    avatarVersion: Long?,
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    online: Boolean? = null,
) {
    Box(modifier) {
        AvatarImage(userId, avatarVersion, name, size)
        // Bolinha de presenca no canto de baixo: verde online, cinza offline.
        if (online != null) {
            val dot = (size.value * 0.28f).coerceIn(10f, 22f).dp
            Box(
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(dot)
                    .border(2.dp, MaterialTheme.colorScheme.background, CircleShape)
                    .background(if (online) VozColors.Live else MaterialTheme.colorScheme.outline, CircleShape)
            )
        }
    }
}

@Composable
private fun AvatarImage(userId: Int, avatarVersion: Long?, name: String, size: Dp) {
    val api = LocalVozApi.current
    val key = "$userId:$avatarVersion"
    var image by remember(key) { mutableStateOf(AvatarCache.get(key)) }

    LaunchedEffect(key) {
        if (avatarVersion == null || image != null || api == null) return@LaunchedEffect
        image = runCatching {
            val bytes = api.avatar(userId)
            withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
        }.getOrNull()?.also { AvatarCache.put(key, it) }
    }

    val color = InitialsPalette[Math.floorMod(userId, InitialsPalette.size)]
    // Fundo solido (tom claro da cor sobre a superficie): transparente, ele
    // ficava lavado sobre a onda da chamada e embolado na pilha de fotos.
    val background = color.copy(alpha = 0.18f).compositeOver(MaterialTheme.colorScheme.surfaceContainerLowest)
    Box(
        modifier = Modifier.size(size).clip(CircleShape).background(background),
        contentAlignment = Alignment.Center,
    ) {
        val current = image
        if (current != null && avatarVersion != null) {
            Image(current, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Text(
                initials(name),
                color = color,
                fontWeight = FontWeight.SemiBold,
                fontSize = (size.value * 0.38f).sp,
            )
        }
    }
}

/** Fotos sobrepostas, para mostrar quem esta na sala sem ocupar espaco. */
@Composable
fun AvatarStack(people: List<Triple<Int, Long?, String>>, max: Int = 4, size: Dp = 26.dp) {
    val shown = people.take(max)
    val extra = people.size - shown.size
    // Espacamento negativo sobrepoe as fotos sem deixar buraco no fim da fila.
    Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
        shown.forEach { (id, version, name) ->
            Avatar(
                userId = id,
                avatarVersion = version,
                name = name,
                size = size,
                modifier = Modifier.border(2.dp, MaterialTheme.colorScheme.surfaceContainerLow, CircleShape),
            )
        }
        if (extra > 0) {
            Box(
                Modifier
                    .size(size)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .border(2.dp, MaterialTheme.colorScheme.surfaceContainerLow, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Text("+$extra", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
            }
        }
    }
}

// ------------------------------------------------------------------ marca

@Composable
fun BrandMark(size: Dp = 56.dp) {
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(size * 0.3f))
            .background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "V",
            color = MaterialTheme.colorScheme.onPrimary,
            fontWeight = FontWeight.ExtraBold,
            fontSize = (size.value * 0.46f).sp,
        )
    }
}

/** Selo verde "ao vivo", usado na lista de grupos. */
@Composable
fun LivePill(text: String) {
    Row(
        Modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.tertiaryContainer)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(MaterialTheme.colorScheme.tertiary))
        Spacer(Modifier.width(6.dp))
        Text(
            text,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

// ------------------------------------------------------------------ recados

enum class NoticeKind { INFO, ERROR }

@Composable
fun Notice(text: String, kind: NoticeKind = NoticeKind.INFO, modifier: Modifier = Modifier) {
    val (bg, fg, icon) = when (kind) {
        NoticeKind.INFO -> Triple(MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer, Icons.Outlined.Info)
        NoticeKind.ERROR -> Triple(MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer, Icons.Outlined.ErrorOutline)
    }
    Row(
        modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(bg).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, color = fg, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(72.dp)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(34.dp))
            }
        }
        Spacer(Modifier.height(18.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(18.dp))
        action()
    }
}

// ------------------------------------------------------------------ campos

@Composable
fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        leadingIcon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                    contentDescription = if (visible) "Esconder senha" else "Mostrar senha",
                )
            }
        },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth(),
    )
}
