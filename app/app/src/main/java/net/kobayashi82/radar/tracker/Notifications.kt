package net.kobayashi82.radar.tracker

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import net.kobayashi82.radar.MainActivity
import net.kobayashi82.radar.R

object Notifications {
    const val SERVICE_ID = 1
    private const val CH_SERVICE = "servicio"
    private const val CH_ALERTS = "avisos"

    fun channels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVICE, "Funcionando en segundo plano", NotificationManager.IMPORTANCE_MIN).apply {
                description = "La notificación fija que Android exige mientras K-Radar comparte tu ubicación"
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERTS, "Amigos cerca", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Cuando un amigo está a menos de 300 m"
            },
        )
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun service(context: Context, text: String): Notification =
        Notification.Builder(context, CH_SERVICE)
            .setSmallIcon(R.drawable.ic_stat_radar)
            .setContentTitle("K-Radar")
            .setContentText(text)
            .setContentIntent(openApp(context))
            .setOngoing(true)
            .setShowWhen(false)
            .build()

    fun updateService(context: Context, text: String) {
        if (!allowed(context)) return
        context.getSystemService(NotificationManager::class.java).notify(SERVICE_ID, service(context, text))
    }

    fun alert(context: Context, friendId: Long, name: String, distanceM: Double) {
        DiagLog.add("Aviso: $name está cerca (~${distanceM.toInt()} m)")
        if (!allowed(context)) return
        val n = Notification.Builder(context, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_radar)
            .setContentTitle("$name está cerca")
            .setContentText("A unos ${distanceM.toInt()} m de ti")
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_SOCIAL)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(1000 + friendId.toInt(), n)
    }

    fun allowed(context: Context): Boolean = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}
