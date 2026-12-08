package net.kobayashi82.radar.tracker

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.ServiceCompat

/**
 * The foreground service (type location) that keeps K-Radar alive with the app closed: Android shows its fixed
 * notification. The work is in [Tracker]; this only holds the process and the ntfy connection open.
 */
class TrackerService : Service() {
    override fun onCreate() {
        super.onCreate()
        Tracker.init(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = Notifications.service(this, Tracker.serviceText())
        try {
            ServiceCompat.startForeground(this, Notifications.SERVICE_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } catch (e: Exception) {
            DiagLog.add("Android no dejó arrancar el servicio: ${e.javaClass.simpleName}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!Tracker.shouldRun()) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!Tracker.status.value.running) {
            DiagLog.add("Servicio en marcha")
            Tracker.serviceStarted()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        Tracker.serviceStopped()
        DiagLog.add("Servicio parado")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
