package net.kobayashi82.radar.tracker

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.location.Location
import android.os.Looper
import android.os.SystemClock
import com.google.android.gms.location.Geofence
import com.google.android.gms.location.GeofencingRequest
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult as FusedResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.kobayashi82.radar.Api
import net.kobayashi82.radar.ApiException
import net.kobayashi82.radar.Fix
import net.kobayashi82.radar.Geo
import net.kobayashi82.radar.LocationResult
import net.kobayashi82.radar.Locator
import net.kobayashi82.radar.Store
import net.kobayashi82.radar.ble.Ble
import org.json.JSONObject

/**
 * Sends this phone's position the way the server says (K-Radar.md §5): FENCE sleeps inside a geofence and only wakes
 * when Android reports leaving it (plus a heartbeat every 30 min with the last known fix, no GPS); NEAR/CLOSE ask for
 * periodic fixes without GPS, and only once the phone has moved (a still phone sends nothing but the heartbeat). A
 * "boost" (someone has the radar open on us, or our own radar with someone within 1 km) means fixes with GPS every
 * 10 s until it expires. Lives in the app process; the foreground service keeps it alive.
 */
object Tracker {
    data class Status(
        val running: Boolean = false,
        val mode: String? = null,
        val fenceRadiusM: Double? = null,
        val intervalS: Int? = null,
        val sentAt: Long? = null,
        val fix: Fix? = null,
        val problem: String? = null,
        val pushConnected: Boolean = false,
        val boostUntil: Long = 0,
        /** Until when someone else has their radar open on us (a push); the rest of [boostUntil] is our own radar. */
        val othersUntil: Long = 0,
        /** Geofences need «allow all the time»; without it FENCE falls back to fixes every few minutes. */
        val fallback: Boolean = false,
    )

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var app: Context
    private val store by lazy { Store(app) }
    private val api by lazy { Api { store.token } }
    private val locator by lazy { Locator(app) }
    private val fused by lazy { LocationServices.getFusedLocationProviderClient(app) }
    private val geofencing by lazy { LocationServices.getGeofencingClient(app) }
    private val mutex = Mutex()
    private var last: LocationResult? = null
    private var updates: Triple<Int, Long, Float>? = null // (priority, interval ms, min distance m) requested now
    private var boostEnd: Job? = null
    private var push: PushClient? = null

    private const val HEARTBEAT_MS = 30 * 60_000L
    private const val FALLBACK_INTERVAL_MS = 5 * 60_000L
    private const val BOOST_INTERVAL_S = 10
    private const val MAX_PRECISE_ACCURACY_M = 100f
    /** NEAR/CLOSE without GPS: no update until the phone moves this much (a still phone sends nothing). */
    private const val NEAR_MIN_MOVE_M = 50f
    private const val CLOSE_MIN_MOVE_M = 15f

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        DiagLog.init(app)
        Notifications.channels(app)
    }

    /** Registered, allowed to locate, not a ghost. */
    fun shouldRun(): Boolean = store.token != null && locator.hasPermission() && !store.ghost

    /** Starts the foreground service if it should run (from the app, a receiver or boot). */
    fun ensureRunning(context: Context) {
        init(context)
        if (!shouldRun()) return
        if (_status.value.running) return
        try {
            context.startForegroundService(Intent(context, TrackerService::class.java))
        } catch (e: Exception) {
            DiagLog.add("No se pudo arrancar el servicio: ${e.javaClass.simpleName}")
        }
    }

    fun stop(context: Context) {
        init(context)
        context.stopService(Intent(context, TrackerService::class.java))
        clearAll()
    }

    // ── service lifecycle ───────────────────────────────────────────

    internal fun serviceStarted() {
        _status.update { it.copy(running = true) }
        Ble.init(app, scope)
        if (push == null) {
            push = PushClient(
                scope,
                config = { api.pushConfig() },
                lastId = { store.pushLastId },
                onMessage = ::onPush,
                onConnected = { on -> _status.update { it.copy(pushConnected = on) } },
            )
        }
        push?.start()
        scope.launch { report("servicio arrancado") }
    }

    internal fun serviceStopped() {
        push?.stop()
        _status.update { it.copy(running = false, pushConnected = false) }
    }

    // ── reports ─────────────────────────────────────────────────────

    /**
     * Sends a position: [given] (from a geofence or periodic update), the system's last one ([useLast], heartbeat),
     * or a fresh one (GPS if the server asked or a boost is on).
     */
    suspend fun report(reason: String, given: Location? = null, useLast: Boolean = false, periodic: Boolean = false) = mutex.withLock {
        if (store.token == null) return@withLock
        if (store.ghost) {
            clearAll()
            return@withLock
        }
        if (periodic && given != null && skipPeriodic(given)) return@withLock
        val precise = last?.highAccuracy == true || boosting()
        val fix = given ?: (if (useLast) locator.last() else null) ?: locator.current(precise)
        if (fix == null) {
            _status.update { it.copy(problem = "No se pudo saber dónde estás: ¿está activada la ubicación?") }
            DiagLog.add("Sin posición ($reason)")
            return@withLock
        }
        try {
            val r = api.sendLocation(fix.latitude, fix.longitude, fix.accuracy)
            last = r
            val now = System.currentTimeMillis()
            _status.update {
                it.copy(
                    mode = r.mode, fenceRadiusM = r.fenceRadiusM, intervalS = r.intervalS, sentAt = now, problem = null,
                    fix = Fix(fix.latitude, fix.longitude, fix.accuracy.toDouble(), now),
                )
            }
            DiagLog.add("Enviada ($reason, ±${fix.accuracy.toInt()} m): ${describe(r)}")
            r.alerts.forEach { Notifications.alert(app, it.friendId, it.name, it.distanceM, it.kind, it.thresholdM) }
            apply(r)
        } catch (e: ApiException) {
            if (e.status == 401) {
                DiagLog.add("Token rechazado: este móvil ya no está registrado")
                store.clearAccount()
                stop(app)
            } else {
                _status.update { it.copy(problem = e.message) }
                DiagLog.add("No se pudo enviar ($reason): ${e.message}")
            }
        }
    }

    /**
     * A periodic fix not worth sending: Fused hands one over right away whenever the request changes (radar opened or
     * closed, new mode), right after a report that already went, and may hand them faster than asked when another app
     * uses GPS (CLOSE went out every 5 s instead of 10); and with GPS on, a stray fix of hundreds of metres (indoors,
     * under a roof) would only make the arrow jump, as long as a good one was sent not long ago.
     */
    private fun skipPeriodic(loc: Location): Boolean {
        val intervalMs = updates?.second ?: return false
        val sinceMs = System.currentTimeMillis() - (_status.value.sentAt ?: 0L)
        if (sinceMs < intervalMs * 3 / 4) return true
        val precise = updates?.first == Priority.PRIORITY_HIGH_ACCURACY
        return precise && loc.accuracy > MAX_PRECISE_ACCURACY_M && sinceMs < 3 * intervalMs
    }

    /** From the app (on open, back from ghost…): a report now, in the background. */
    fun reportSoon(context: Context, reason: String) {
        init(context)
        scope.launch { report(reason) }
    }

    private fun describe(r: LocationResult): String = when (r.mode) {
        "FENCE" -> "FENCE, zona de ${formatM(r.fenceRadiusM ?: 0.0)}"
        "GHOST" -> "modo fantasma"
        else -> "${r.mode}, cada ${r.intervalS} s" + if (r.highAccuracy) " con GPS" else ""
    }

    private fun formatM(m: Double) = if (m >= 1000) "${"%.1f".format(m / 1000)} km" else "${m.toInt()} m"

    // ── modes ───────────────────────────────────────────────────────

    private fun boosting() = System.currentTimeMillis() < _status.value.boostUntil

    private fun apply(r: LocationResult) {
        val boost = boosting()
        when {
            r.mode == "GHOST" -> clearAll()
            boost || r.mode == "NEAR" || r.mode == "CLOSE" -> {
                removeFence()
                val interval = if (boost) minOf(r.intervalS, BOOST_INTERVAL_S) else r.intervalS
                // -- GPS only with a radar open on us, or when the server asks for one good fix (the last was rough)
                val precise = boost || r.highAccuracy
                val minMove = when {
                    precise -> 0f
                    r.mode == "CLOSE" -> CLOSE_MIN_MOVE_M
                    else -> NEAR_MIN_MOVE_M
                }
                requestUpdates(if (precise) Priority.PRIORITY_HIGH_ACCURACY else Priority.PRIORITY_BALANCED_POWER_ACCURACY,
                    interval * 1000L, minMove)
                _status.update { it.copy(fallback = false) }
            }
            r.mode == "FENCE" && r.fenceLat != null && r.fenceLon != null && r.fenceRadiusM != null -> {
                store.saveFence(r.fenceLat, r.fenceLon, r.fenceRadiusM)
                if (locator.hasBackground()) {
                    removeUpdates()
                    addFence(r.fenceLat, r.fenceLon, r.fenceRadiusM)
                    _status.update { it.copy(fallback = false) }
                } else {
                    // -- No «allow all the time»: no geofences. Rough fixes every few minutes, reported only outside.
                    removeFence()
                    requestUpdates(Priority.PRIORITY_BALANCED_POWER_ACCURACY, FALLBACK_INTERVAL_MS, minDistance = (r.fenceRadiusM / 2).toFloat())
                    _status.update { it.copy(fallback = true) }
                }
            }
        }
        // -- The last metres: Bluetooth only when someone is near (CLOSE) or a radar is open on them (phase 6)
        Ble.init(app, scope)
        Ble.setActive(r.mode == "CLOSE" || boost, api)
        scheduleHeartbeat()
        Notifications.updateService(app, serviceText())
    }

    fun serviceText(): String {
        val s = _status.value
        return when {
            store.ghost -> "Modo fantasma: no compartes tu ubicación"
            boosting() && System.currentTimeMillis() < s.othersUntil -> "Alguien te tiene en su radar: posición cada 10 s"
            boosting() -> "Tienes el radar abierto con alguien cerca: posición cada 10 s"
            s.mode == "FENCE" -> "Lejos de todos: en reposo hasta salir de tu zona (${formatM(s.fenceRadiusM ?: 0.0)})"
            s.mode == "NEAR" -> "Hay alguien a menos de 500 m: posición cuando te mueves"
            s.mode == "CLOSE" -> "Hay alguien muy cerca: posición cuando te mueves"
            else -> "Compartiendo tu ubicación con tus amigos"
        }
    }

    /** CLOSE until [untilMs]: someone has the radar open on us (push) or our own radar has someone near. */
    fun boost(untilMs: Long, reason: String) {
        val wasBoosting = boosting()
        if (reason == "push" && untilMs > _status.value.othersUntil) {
            _status.update { it.copy(othersUntil = untilMs) }
            Notifications.updateService(app, serviceText())
        }
        if (untilMs <= _status.value.boostUntil) return
        _status.update { it.copy(boostUntil = untilMs) }
        if (!wasBoosting) {
            DiagLog.add("Modo radar ($reason) durante ${(untilMs - System.currentTimeMillis()) / 60_000 + 1} min")
            // -- Bluetooth at once, without waiting for the report (it may take a while to get a fix, or fail)
            if (!store.ghost) {
                Ble.init(app, scope)
                Ble.setActive(true, api)
            }
        }
        boostEnd?.cancel()
        boostEnd = scope.launch {
            if (!wasBoosting) report("radar abierto")
            delay(untilMs - System.currentTimeMillis())
            // -- Over: back to what the server said
            val l = last
            if (l != null) apply(l) else Ble.setActive(false, api)
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestUpdates(priority: Int, intervalMs: Long, minDistance: Float = 0f) {
        val wanted = Triple(priority, intervalMs, minDistance)
        if (updates == wanted) return
        removeUpdates()
        val request = LocationRequest.Builder(priority, intervalMs)
            .setMinUpdateIntervalMillis(intervalMs)
            .setMinUpdateDistanceMeters(minDistance)
            .build()
        runCatching { fused.requestLocationUpdates(request, callback, Looper.getMainLooper()) }
            .onSuccess { updates = wanted }
            .onFailure { DiagLog.add("No se pudieron pedir posiciones: ${it.javaClass.simpleName}") }
    }

    private fun removeUpdates() {
        if (updates == null) return
        fused.removeLocationUpdates(callback)
        updates = null
    }

    private val callback = object : LocationCallback() {
        override fun onLocationResult(result: FusedResult) {
            val loc = result.lastLocation ?: return
            val s = _status.value
            // -- Fallback FENCE: only when outside the zone (or it's time for the heartbeat)
            if (s.fallback && s.mode == "FENCE") {
                val f = store.fence ?: return
                if (Geo.distanceM(f.lat, f.lon, loc.latitude, loc.longitude) <= f.radiusM) return
            }
            scope.launch { report("periódica", given = loc, periodic = true) }
        }
    }

    private fun fenceIntent(): PendingIntent = PendingIntent.getBroadcast(
        app, 1, Intent(app, GeofenceReceiver::class.java),
        // -- The system adds the event to it: mutable
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    @SuppressLint("MissingPermission")
    private fun addFence(lat: Double, lon: Double, radius: Double) {
        val fence = Geofence.Builder()
            .setRequestId("zona")
            .setCircularRegion(lat, lon, radius.toFloat())
            .setExpirationDuration(Geofence.NEVER_EXPIRE)
            .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_EXIT)
            .setNotificationResponsiveness(0)
            .build()
        val request = GeofencingRequest.Builder().setInitialTrigger(0).addGeofence(fence).build()
        geofencing.addGeofences(request, fenceIntent())
            .addOnFailureListener { DiagLog.add("No se pudo poner la zona: ${it.message}") }
    }

    private fun removeFence() {
        geofencing.removeGeofences(fenceIntent())
        store.clearFence()
    }

    private fun clearAll() {
        if (!::app.isInitialized) return
        removeUpdates()
        removeFence()
        cancelHeartbeat()
        Ble.setActive(false, api)
        last = null
    }

    // ── heartbeat (every 30 min, the last known fix) ───────────────

    private fun heartbeatIntent(): PendingIntent = PendingIntent.getBroadcast(
        app, 2, Intent(app, HeartbeatReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun scheduleHeartbeat() {
        val alarms = app.getSystemService(AlarmManager::class.java)
        alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + HEARTBEAT_MS, heartbeatIntent())
    }

    private fun cancelHeartbeat() = app.getSystemService(AlarmManager::class.java).cancel(heartbeatIntent())

    // ── pushes (ntfy) ───────────────────────────────────────────────

    private fun onPush(id: String, time: Long, message: JSONObject) {
        store.pushLastId = id
        val ageS = System.currentTimeMillis() / 1000 - time
        when (message.optString("t")) {
            "wake" -> if (ageS < 120) {
                DiagLog.add("Push: piden tu posición")
                scope.launch { report("push") }
            }
            "radar" -> {
                val until = message.optLong("until") * 1000
                if (until > System.currentTimeMillis()) scope.launch { boost(until, "push") }
            }
            "group" -> if (ageS < 86_400) {
                Notifications.groupRequest(app, message.optString("group"), message.optString("by"))
            }
            "car" -> if (ageS < 1800) {
                Notifications.car(app, message.optString("name"),
                    if (message.isNull("distance_m")) null else message.optDouble("distance_m"),
                    message.optDouble("lat"), message.optDouble("lon"))
            }
            "alert" -> if (ageS < 600) {
                scope.launch {
                    val name = message.optString("name")
                    Notifications.alert(app, name.hashCode().toLong() and 0xffff, name, message.optDouble("distance_m"),
                        message.optString("kind", "near"), message.optDouble("threshold_m", 300.0))
                }
            }
        }
    }

    // ── receivers ───────────────────────────────────────────────────

    /** A geofence exit: report the location that triggered it (fresh, no extra fix). */
    internal fun onFenceExit(location: Location?) {
        val f = store.fence
        if (f != null && location != null) {
            val d = Geo.distanceM(f.lat, f.lon, location.latitude, location.longitude)
            val mins = (System.currentTimeMillis() - f.setAt) / 60_000
            DiagLog.add(
                "Salida de la zona: a ${d.toInt()} m del centro (radio ${f.radiusM.toInt()} m, " +
                    "${(d - f.radiusM).toInt()} m pasado el borde, ±${location.accuracy.toInt()} m) a los $mins min",
            )
        }
    }

    internal fun heartbeatDue() = DiagLog.add("Latido")
}
