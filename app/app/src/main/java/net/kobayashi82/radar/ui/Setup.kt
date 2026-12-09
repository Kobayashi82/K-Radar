package net.kobayashi82.radar.ui

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import net.kobayashi82.radar.AppViewModel
import net.kobayashi82.radar.Screen
import net.kobayashi82.radar.Store
import net.kobayashi82.radar.ble.Ble
import net.kobayashi82.radar.tracker.Tracker

/** The steps for K-Radar to keep working with the app closed (K-Radar.md phase 4), and whether each is done. */
object SetupSteps {
    val isXiaomi: Boolean
        get() = Build.MANUFACTURER.lowercase() in setOf("xiaomi", "redmi", "poco")

    fun granted(context: Context, permission: String) =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    fun fine(c: Context) = granted(c, Manifest.permission.ACCESS_FINE_LOCATION)
    fun background(c: Context) = granted(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    fun notifications(c: Context) = Build.VERSION.SDK_INT < 33 || granted(c, Manifest.permission.POST_NOTIFICATIONS)
    fun battery(c: Context) = c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)
    fun xiaomi(c: Context) = !isXiaomi || Store(c).autostartDone
    fun bluetooth(c: Context) = Ble.permitted(c)

    fun pending(c: Context): Int =
        listOf(fine(c), background(c), notifications(c), battery(c), xiaomi(c), bluetooth(c)).count { !it }

    /** Without these it does not work with the app closed at all (the rest only make it steadier). */
    fun essentialPending(c: Context): Int = listOf(fine(c), background(c), notifications(c)).count { !it }
}

private fun appDetails(c: Context) =
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${c.packageName}"))

/** MIUI/HyperOS settings pages; the first that exists opens (they move between versions). */
private fun openFirst(c: Context, intents: List<Intent>) {
    for (i in intents) {
        try {
            c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: Exception) {
        }
    }
    c.startActivity(appDetails(c).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

private fun miuiAutostart(c: Context) = openFirst(c, listOf(
    Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
    Intent("miui.intent.action.OP_AUTO_START").addCategory(Intent.CATEGORY_DEFAULT),
))

private fun miuiBatterySaver(c: Context) = openFirst(c, listOf(
    Intent().setComponent(ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"))
        .putExtra("package_name", c.packageName).putExtra("package_label", "K-Radar"),
))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(vm: AppViewModel) {
    val context = LocalContext.current
    // -- Re-check everything when coming back from Android's settings
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        tick++
        vm.permissionChanged()
        onPauseOrDispose { }
    }
    val refresh = { tick++; vm.permissionChanged() }
    val askFine = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }
    val askBackground = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        refresh()
        if (!ok) context.startActivity(appDetails(context))
    }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }
    val askBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    val store = remember { Store(context) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Con la app cerrada") },
                navigationIcon = {
                    IconButton(onClick = { vm.go(Screen.Main) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Volver")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize().padding(padding).navigationBarsPadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    "Para que tus amigos te vean y te lleguen los avisos con la app cerrada, Android tiene que dejar a " +
                        "K-Radar funcionar en segundo plano. Gasta poco: lejos de todos, el móvil duerme y solo despierta al " +
                        "salir de su zona.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item(key = "fine$tick") {
                Step(1, "Ubicación precisa", "Para saber a qué distancia estáis.", SetupSteps.fine(context)) {
                    Button(onClick = { askFine.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)) }) {
                        Text("Permitir")
                    }
                }
            }
            item(key = "bg$tick") {
                Step(2, "Ubicación «Permitir todo el tiempo»",
                    "Sin esto no hay zonas (geocercas) y el móvil gasta más. En la pantalla que se abre, elige «Permitir todo el tiempo».",
                    SetupSteps.background(context)) {
                    Button(enabled = SetupSteps.fine(context), onClick = { askBackground.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) }) {
                        Text("Abrir")
                    }
                }
            }
            item(key = "not$tick") {
                Step(3, "Notificaciones", "Para avisarte cuando un amigo está cerca.", SetupSteps.notifications(context)) {
                    Button(onClick = {
                        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }) { Text("Permitir") }
                }
            }
            item(key = "bat$tick") {
                Step(4, "Sin optimización de batería",
                    "Si no, Android corta la conexión de K-Radar cuando el móvil está en reposo y no le llegan los avisos.",
                    SetupSteps.battery(context)) {
                    Button(onClick = {
                        try {
                            context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
                        } catch (_: Exception) {
                            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }
                    }) { Text("Quitar") }
                }
            }
            if (SetupSteps.isXiaomi) {
                item(key = "mi$tick") {
                    Step(5, "Xiaomi: inicio automático y ahorro de batería",
                        "MIUI/HyperOS cierra las apps por su cuenta. Activa «Inicio automático» para K-Radar y, en " +
                            "«Ahorro de batería», elige «Sin restricciones». Android no deja comprobarlo: márcalo cuando lo hayas hecho.",
                        store.autostartDone) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { miuiAutostart(context) }) { Text("Inicio automático") }
                                OutlinedButton(onClick = { miuiBatterySaver(context) }) { Text("Ahorro de batería") }
                            }
                            TextButton(onClick = { store.autostartDone = true; refresh() }) { Text("Ya está hecho") }
                        }
                    }
                }
            }
            item(key = "bt$tick") {
                Step(if (SetupSteps.isXiaomi) 6 else 5, "Bluetooth: dispositivos cercanos",
                    "Para afinar en los últimos metros: tu móvil y el de tu amigo se reconocen por Bluetooth con un código " +
                        "que cambia cada 10 minutos. Solo se usa cuando estáis a menos de 300 m.",
                    SetupSteps.bluetooth(context)) {
                    Button(onClick = {
                        if (Build.VERSION.SDK_INT >= 31) {
                            askBluetooth.launch(arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_ADVERTISE))
                        }
                    }) { Text("Permitir") }
                }
            }
            item(key = "status$tick") {
                val s = Tracker.status.value
                Spacer(Modifier.height(6.dp))
                Text(
                    if (s.running) "K-Radar está funcionando en segundo plano." else "El servicio de K-Radar no está en marcha.",
                    color = if (s.running) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun Step(n: Int, title: String, text: String, done: Boolean, action: @Composable () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(16.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(16.dp)) {
            Box(
                Modifier.size(28.dp).background(
                    if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape,
                ),
                contentAlignment = Alignment.Center,
            ) {
                if (done) Icon(Icons.Filled.Check, contentDescription = "Hecho", tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(18.dp))
                else Text("$n", style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(2.dp))
                Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!done) {
                    Spacer(Modifier.height(10.dp))
                    action()
                }
            }
        }
    }
}
