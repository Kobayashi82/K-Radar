package net.kobayashi82.radar

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import net.kobayashi82.radar.ui.App
import net.kobayashi82.radar.ui.RadarTheme
import net.kobayashi82.radar.update.UpdateState
import net.kobayashi82.radar.update.Updater

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel by viewModels()

    /** Back from «allow installing apps from K-Radar»: carry on with the update if it was allowed. */
    private val installPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Updater.mayInstall(this)) startUpdate()
        else vm.say("Sin ese permiso K-Radar no puede actualizarse sola")
    }

    private val locationPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.permissionChanged()
        if (vm.ui.value.locationAllowed != true && !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)) {
            // -- Android no longer asks («no volver a preguntar»): the app's settings page
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleLink(intent)
        setContent {
            RadarTheme {
                val ui by vm.ui.collectAsState()
                val update by Updater.state.collectAsState()
                BackHandler(enabled = ui.registered && ui.screen != Screen.Main) {
                    vm.go(
                        when (ui.screen) {
                            Screen.Diagnostics -> Screen.Settings
                            Screen.Find -> Screen.Radar
                            else -> Screen.Main
                        },
                    )
                }
                App(vm, ui, update, onInstallUpdate = ::onInstallUpdate, onAllowLocation = ::askLocation)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleLink(intent)
    }

    /** radar.<dominio>/i/<código>: an invite link (App Link). */
    private fun handleLink(intent: Intent?) {
        val uri = intent?.data ?: return
        if (intent.action != Intent.ACTION_VIEW) return
        vm.openLink(net.kobayashi82.radar.ui.codeFrom(uri.toString()))
        intent.data = null
    }

    override fun onResume() {
        super.onResume()
        vm.checkUpdate()
        vm.onResume()
    }

    override fun onPause() {
        super.onPause()
        vm.stopRadar()
    }

    private fun askLocation() {
        locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    private fun onInstallUpdate() {
        if (Updater.mayInstall(this)) startUpdate()
        else installPermission.launch(Updater.permissionIntent(this))
    }

    private fun startUpdate() {
        val release = (Updater.state.value as? UpdateState.Available)?.release ?: return
        vm.installUpdate(release)
    }
}
