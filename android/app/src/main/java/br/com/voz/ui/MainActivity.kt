package br.com.voz.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import br.com.voz.R
import br.com.voz.VozApp
import br.com.voz.call.CallPhase
import br.com.voz.ui.theme.VozTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val app get() = application as VozApp

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* o resultado e tratado na hora de ligar, nao aqui */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Desenha atras das barras do sistema; cada tela cuida do proprio recuo.
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        requestCallPermissions()

        setContent {
            VozTheme(api = app.api) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    val token by app.session.tokenFlow.collectAsState(initial = null)
                    val mustChangePassword by app.session.mustChangePasswordFlow.collectAsState(initial = false)
                    val authNotice by app.authNotice.collectAsStateWithLifecycle()
                    // Lido antes de mostrar a entrada, para ela ja abrir no modo certo.
                    val lastUsername by produceState<String?>(initialValue = null, token) {
                        value = app.session.lastUsername()
                    }
                    val callState by app.callManager.state.collectAsStateWithLifecycle()

                    // Chamada ativa tem prioridade sobre qualquer tela.
                    LaunchedEffect(callState.phase) {
                        if (callState.phase == CallPhase.ACTIVE || callState.phase == CallPhase.OUTGOING) {
                            startActivity(Intent(this@MainActivity, OngoingCallActivity::class.java))
                        }
                    }

                    Box(Modifier.fillMaxSize()) {
                        if (token == null) {
                            AuthScreen(
                                api = app.api,
                                devicePayload = { app.devicePayload(null) },
                                notice = authNotice,
                                lastUsername = lastUsername,
                                onNoticeShown = app::clearAuthNotice,
                                onAuthenticated = {
                                    app.callManager.begin()
                                    app.refreshPushToken()
                                },
                            )
                        } else if (mustChangePassword) {
                            ForcedPasswordChangeScreen(app = app)
                        } else {
                            HomeScreen(app = app)
                            BatteryExemptionPrompt(app)
                        }
                    }
                }
            }
        }
    }

    private fun requestCallPermissions() {
        val wanted = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        permissionLauncher.launch(wanted.toTypedArray())
    }
}

/**
 * Xiaomi, Oppo e algumas linhas da Samsung fecham o app em segundo plano de
 * forma agressiva, e ai a ligacao simplesmente nao toca. Pedir a isencao no
 * primeiro uso resolve a maior parte dos casos. Perguntamos uma vez so.
 */
@Composable
fun BatteryExemptionPrompt(app: VozApp) {
    val context = LocalContext.current
    var visible by remember { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    LaunchedEffect(Unit) {
        visible = !app.session.batteryPromptShown() && !isIgnoringBatteryOptimizations(context)
    }

    if (!visible) return

    AlertDialog(
        onDismissRequest = { visible = false },
        title = { Text(stringResource(R.string.bateria_titulo)) },
        text = { Text(stringResource(R.string.bateria_texto)) },
        confirmButton = {
            TextButton(onClick = {
                visible = false
                scope.launch { app.session.markBatteryPromptShown() }
                openBatterySettings(context)
            }) { Text(stringResource(R.string.bateria_liberar)) }
        },
        dismissButton = {
            TextButton(onClick = {
                visible = false
                scope.launch { app.session.markBatteryPromptShown() }
            }) { Text(stringResource(R.string.bateria_depois)) }
        },
    )
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val power = context.getSystemService(PowerManager::class.java) ?: return true
    return power.isIgnoringBatteryOptimizations(context.packageName)
}

private fun openBatterySettings(context: Context) {
    // O dialogo direto e recusado em varias ROMs, entao caimos para a lista
    // de configuracoes, que sempre existe.
    val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        .setData(Uri.parse("package:${context.packageName}"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(direct) }.onFailure {
        runCatching { context.startActivity(fallback) }
    }
}
