package net.kobayashi82.radar.tracker

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import net.kobayashi82.radar.MainActivity
import net.kobayashi82.radar.R
import net.kobayashi82.radar.ui.formatDistance

object Notifications {
    const val SERVICE_ID = 1
    /** The fixed notification's channel: it can be hidden on its own, alerts keep coming (Ajustes → Notificación fija). */
    const val CH_SERVICE = "servicio"
    private const val CH_ALERTS = "avisos"
    private const val CH_CAR = "coche"

    fun channels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVICE, "Funcionando en segundo plano", NotificationManager.IMPORTANCE_MIN).apply {
                description = "La notificación fija que Android exige mientras K-Radar comparte tu ubicación"
                setShowBadge(false)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_ALERTS, "Avisos", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Cuando un amigo se acerca o se aleja más de lo que hayas puesto en tus avisos"
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_CAR, "Coche", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Cuando el coche se mueve y tú no estás con él"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 600, 250, 600, 250, 600)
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

    /** An alert rule fired: «Ana está a menos de 2 km» (near) or «Ana está a más de 5 km» (far). */
    fun alert(context: Context, friendId: Long, name: String, distanceM: Double, kind: String, thresholdM: Double) {
        val near = kind != "far"
        val title = "$name está a ${if (near) "menos" else "más"} de ${formatDistance(thresholdM)}"
        DiagLog.add("Aviso: $title (~${distanceM.toInt()} m)")
        if (!allowed(context)) return
        val n = Notification.Builder(context, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_radar)
            .setContentTitle(title)
            .setContentText("Ahora mismo, a unos ${formatDistance(distanceM)} de ti")
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_SOCIAL)
            .build()
        val id = 1000 + ((friendId * 31 + thresholdM.toLong() + if (near) 0 else 7) and 0xffff).toInt()
        context.getSystemService(NotificationManager::class.java).notify(id, n)
    }

    /** «Scénic se está moviendo sin ti»: tapping it opens the map where the car was. */
    fun car(context: Context, name: String, distanceM: Double?, lat: Double, lon: Double) {
        val title = if (distanceM == null) "$name se mueve y no sé dónde estás" else "$name se está moviendo sin ti"
        DiagLog.add("Coche: $title")
        if (!allowed(context)) return
        val map = Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon(${Uri.encode(name)})"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val tap = PendingIntent.getActivity(context, 2, map, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = if (distanceM == null) "Toca para ver dónde está" else "Estás a ${formatDistance(distanceM)}. Toca para verlo en el mapa"
        val n = Notification.Builder(context, CH_CAR)
            .setSmallIcon(R.drawable.ic_stat_radar)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_ALARM)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(800, n)
    }

    /** «Koba te añade a «Trabajo»»: accept or refuse in the app. */
    fun groupRequest(context: Context, group: String, by: String) {
        DiagLog.add("Invitación al grupo «$group»")
        if (!allowed(context)) return
        val n = Notification.Builder(context, CH_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_radar)
            .setContentTitle("$by te añade a «$group»")
            .setContentText("Ábrela para aceptar o rechazar: si entras, te verán todos los del grupo")
            .setContentIntent(openApp(context))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_SOCIAL)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(900 + (group.hashCode() and 0x3f), n)
    }

    fun allowed(context: Context): Boolean = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}
