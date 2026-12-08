package net.kobayashi82.radar.tracker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingEvent
import kotlinx.coroutines.launch

/** Runs [block] in the tracker's scope, keeping the broadcast alive until it ends (the process may be cold). */
private fun BroadcastReceiver.work(context: Context, block: suspend () -> Unit) {
    Tracker.init(context)
    val pending = goAsync()
    Tracker.scope.launch {
        try {
            Tracker.ensureRunning(context)
            block()
        } finally {
            pending.finish()
        }
    }
}

/** Android says the phone left its zone (FENCE): report now, with the fix that triggered it. */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val event = GeofencingEvent.fromIntent(intent) ?: return
        if (event.hasError() || event.geofenceTransition != Geofence.GEOFENCE_TRANSITION_EXIT) return
        work(context) {
            Tracker.onFenceExit(event.triggeringLocation)
            Tracker.report("salida de la zona", given = event.triggeringLocation)
        }
    }
}

/** Every 30 min: the last known position (no GPS), so last_seen and far distances stay fresh. */
class HeartbeatReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        work(context) {
            Tracker.heartbeatDue()
            Tracker.report("latido", useLast = true)
        }
    }
}

/** After a restart or an update the geofence and the alarm are gone: start again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Tracker.init(context)
        DiagLog.add(if (intent.action == Intent.ACTION_BOOT_COMPLETED) "Móvil encendido" else "App actualizada")
        Tracker.ensureRunning(context)
    }
}
