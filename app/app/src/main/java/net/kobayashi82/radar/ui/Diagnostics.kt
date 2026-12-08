package net.kobayashi82.radar.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.kobayashi82.radar.AppViewModel
import net.kobayashi82.radar.BuildConfig
import net.kobayashi82.radar.Screen
import net.kobayashi82.radar.UiState
import net.kobayashi82.radar.tracker.DiagLog
import net.kobayashi82.radar.tracker.Tracker

/** What the tracker is doing and its log (to measure the geofence latency and the battery, K-Radar.md phase 4). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagnosticsScreen(vm: AppViewModel, ui: UiState) {
    val context = LocalContext.current
    var lines by remember { mutableStateOf(DiagLog.read()) }
    val s = ui.tracker
    val status = listOf(
        "Versión" to BuildConfig.VERSION_NAME,
        "Servicio" to if (s.running) "en marcha" else "parado",
        "Modo" to (s.mode ?: "—") + if (s.fallback) " (sin zonas: falta «Permitir todo el tiempo»)" else "",
        "Zona" to (s.fenceRadiusM?.let { formatDistance(it) } ?: "—"),
        "Cada" to (s.intervalS?.let { "$it s" } ?: "—"),
        "Última enviada" to (s.sentAt?.let { formatAgo(it / 1000) } ?: "—"),
        "Push (ntfy)" to if (s.pushConnected) "conectado" else "desconectado",
        "Modo radar" to if (s.boostUntil > System.currentTimeMillis()) "sí" else "no",
        "Estado" to Tracker.serviceText(),
        "Bluetooth" to with(ui.bleState) {
            when {
                problem != null -> problem
                !on -> "apagado (solo a menos de 300 m o con el radar abierto)"
                else -> "anunciando $advertising" + (if (rotating) " (por turnos)" else "") + ", " +
                    (if (scanning) "buscando" else "sin buscar") + (if (fast) " rápido" else "") + " · oídos: ${ui.ble.size}"
            }
        },
    )
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Diagnóstico") },
                navigationIcon = {
                    IconButton(onClick = { vm.go(Screen.Settings) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                    }
                },
                actions = {
                    IconButton(onClick = { lines = DiagLog.read() }) { Icon(Icons.Filled.Refresh, contentDescription = "Actualizar") }
                    IconButton(onClick = {
                        val text = status.joinToString("\n") { "${it.first}: ${it.second}" } + "\n\n" + DiagLog.read().joinToString("\n")
                        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("K-Radar", text))
                        Toast.makeText(context, "Copiado", Toast.LENGTH_SHORT).show()
                    }) { Icon(Icons.Filled.Share, contentDescription = "Copiar") }
                    IconButton(onClick = { DiagLog.clear(); lines = emptyList() }) { Icon(Icons.Filled.Delete, contentDescription = "Borrar") }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).navigationBarsPadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(status) { (k, v) ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text(k, Modifier.weight(0.4f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    Text(v, Modifier.weight(0.6f), style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                HorizontalDivider(Modifier.padding(vertical = 10.dp), color = MaterialTheme.colorScheme.outlineVariant)
                Text("Registro (lo más nuevo arriba)", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            }
            items(lines) { line ->
                Column(Modifier.padding(vertical = 3.dp)) {
                    Text(line, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 14.sp)
                }
            }
        }
    }
}
