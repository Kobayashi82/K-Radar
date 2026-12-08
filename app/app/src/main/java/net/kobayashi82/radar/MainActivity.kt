package net.kobayashi82.radar

import android.os.Bundle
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

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            RadarTheme {
                val ui by vm.ui.collectAsState()
                val update by Updater.state.collectAsState()
                BackHandler(enabled = ui.registered && ui.screen != Screen.Main) { vm.go(Screen.Main) }
                App(vm, ui, update, onInstallUpdate = ::onInstallUpdate)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.checkUpdate()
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
