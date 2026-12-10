package net.kobayashi82.radar.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.kobayashi82.radar.Api
import net.kobayashi82.radar.tracker.DiagLog
import java.util.UUID
import kotlin.math.pow

/**
 * The last metres by Bluetooth (K-Radar.md phase 6). While on (CLOSE mode, or a radar open with someone within 1 km),
 * the phone advertises one rotating ID per friend ([BleIds]) and scans for theirs. The signal (RSSI) of each friend,
 * smoothed with a small Kalman filter, says roughly how near they are: «muy cerca», «cerca», «a unos metros».
 */
object Ble {
    /** A friend heard over Bluetooth: smoothed signal (dBm) and when. */
    data class Reading(val friendId: Long, val rssi: Double, val lastSeenMs: Long) {
        val label: String
            get() = when {
                rssi >= -62 -> "Muy cerca"
                rssi >= -74 -> "Cerca"
                rssi >= -86 -> "A unos metros"
                else -> "Al alcance del Bluetooth"
            }

        /** A rough distance from the signal (log-distance model): only to give an idea, ± a lot. */
        val metres: Double get() = 10.0.pow((MEASURED_POWER - rssi) / (10 * PATH_LOSS)).coerceIn(0.5, 60.0)

        /** 0…1 for a meter. */
        val strength: Float get() = ((rssi + 100) / 55).toFloat().coerceIn(0f, 1f)
    }

    data class State(
        val on: Boolean = false,
        val fast: Boolean = false,
        val advertising: Int = 0,
        val rotating: Boolean = false,
        val scanning: Boolean = false,
        val problem: String? = null,
    )

    private const val MEASURED_POWER = -60.0 // RSSI at 1 m, typical for a phone at medium power
    private const val PATH_LOSS = 2.5 // indoors/outdoors with people around
    private const val FORGET_MS = 20_000L

    private val _readings = MutableStateFlow<Map<Long, Reading>>(emptyMap())
    val readings: StateFlow<Map<Long, Reading>> = _readings.asStateFlow()
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private lateinit var app: Context
    private lateinit var scope: CoroutineScope
    private var keys: Map<Long, ByteArray> = emptyMap()
    private var keysAt = 0L
    private val sets = mutableMapOf<Long, AdvertisingSet>()
    private var rotationSet: AdvertisingSet? = null
    private var uuidToFriend: Map<UUID, Long> = emptyMap()
    private val filters = mutableMapOf<Long, Kalman>()
    private var cycle: Job? = null
    private var wanted = false
    private var fast = false

    fun init(context: Context, scope: CoroutineScope) {
        if (::app.isInitialized) return
        app = context.applicationContext
        this.scope = scope
    }

    private val adapter get() = app.getSystemService(BluetoothManager::class.java)?.adapter

    fun permitted(context: Context): Boolean = if (Build.VERSION.SDK_INT >= 31) {
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED
    } else {
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    fun enabled(): Boolean = ::app.isInitialized && adapter?.isEnabled == true

    /** On or off (from the tracker: CLOSE, or a radar boost). */
    fun setActive(on: Boolean, api: Api) {
        if (!::app.isInitialized || on == wanted) return
        wanted = on
        if (on) start(api) else stop()
    }

    /** The radar or «Buscar» screen is open: scan as fast as possible. */
    fun setFast(on: Boolean) {
        if (fast == on) return
        fast = on
        _state.update { it.copy(fast = on) }
        if (wanted) restartScan()
    }

    private fun start(api: Api) {
        cycle?.cancel()
        cycle = scope.launch {
            while (true) {
                if (System.currentTimeMillis() - keysAt > 10 * 60_000L || keys.isEmpty()) {
                    try {
                        keys = api.bleKeys().associate { it.friendId to Base64.decode(it.key, Base64.DEFAULT) }
                        keysAt = System.currentTimeMillis()
                    } catch (e: Exception) {
                        DiagLog.add("Bluetooth: no se pudieron pedir las claves")
                    }
                }
                when {
                    !permitted(app) -> _state.update { it.copy(on = false, problem = "Falta el permiso de dispositivos cercanos") }
                    !enabled() -> _state.update { it.copy(on = false, problem = "El Bluetooth está apagado") }
                    keys.isEmpty() -> _state.update { it.copy(on = false, problem = "Sin amigos a los que buscar") }
                    else -> {
                        _state.update { it.copy(on = true, problem = null) }
                        refreshIds()
                    }
                }
                // -- Until the next window (new IDs), or a minute if something was missing
                val next = BleIds.nextWindowAtMs(System.currentTimeMillis()) - System.currentTimeMillis() + 500
                delay(if (_state.value.on) next else 60_000L)
                forgetOld()
            }
        }
        forgetter?.cancel()
        forgetter = scope.launch {
            while (true) {
                delay(5_000)
                forgetOld()
            }
        }
    }

    private var forgetter: Job? = null

    private fun stop() {
        pendingScan?.cancel()
        pendingScan = null
        cycle?.cancel()
        cycle = null
        forgetter?.cancel()
        forgetter = null
        stopAdvertising()
        stopScan()
        _readings.value = emptyMap()
        filters.clear()
        _state.value = State(fast = fast)
    }

    private fun forgetOld() {
        val now = System.currentTimeMillis()
        val old = _readings.value.filterValues { now - it.lastSeenMs > FORGET_MS }.keys
        if (old.isEmpty()) return
        old.forEach { filters.remove(it) }
        _readings.update { it - old }
    }

    /** New window: advertise the new IDs and listen for prev/current/next. */
    private fun refreshIds() {
        val now = System.currentTimeMillis()
        uuidToFriend = keys.flatMap { (id, key) -> BleIds.accepted(key, now).map { it to id } }.toMap()
        stopAdvertising()
        startAdvertising(keys.mapValues { (_, key) -> BleIds.id(key, BleIds.window(now)) })
        restartScan()
    }

    // ── advertising ─────────────────────────────────────────────────

    private fun data(uuid: UUID) = AdvertiseData.Builder()
        .addServiceUuid(ParcelUuid(uuid))
        .setIncludeDeviceName(false)
        .setIncludeTxPowerLevel(false)
        .build()

    private val parameters
        get() = AdvertisingSetParameters.Builder()
            .setLegacyMode(true)
            .setConnectable(false)
            .setScannable(false)
            .setInterval(AdvertisingSetParameters.INTERVAL_MEDIUM)
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_MEDIUM)
            .build()

    @SuppressLint("MissingPermission")
    private fun startAdvertising(ids: Map<Long, UUID>) {
        val advertiser = adapter?.bluetoothLeAdvertiser ?: return
        var failedTooMany = false
        ids.forEach { (friend, uuid) ->
            if (failedTooMany) return@forEach
            val cb = object : AdvertisingSetCallback() {
                override fun onAdvertisingSetStarted(set: AdvertisingSet?, txPower: Int, status: Int) {
                    if (status == ADVERTISE_SUCCESS && set != null) {
                        sets[friend] = set
                        _state.update { it.copy(advertising = sets.size) }
                    } else if (status == ADVERTISE_FAILED_TOO_MANY_ADVERTISERS && !failedTooMany) {
                        // -- This phone can't hold one set per friend: one set, changing friend every few seconds
                        failedTooMany = true
                        scope.launch { rotate(ids) }
                    } else if (status != ADVERTISE_SUCCESS) {
                        DiagLog.add("Bluetooth: no se pudo anunciar (código $status)")
                    }
                }
            }
            try {
                advertiser.startAdvertisingSet(parameters, data(uuid), null, null, null, cb)
                callbacks.add(cb)
            } catch (e: Exception) {
                DiagLog.add("Bluetooth: no se pudo anunciar (${e.javaClass.simpleName})")
            }
        }
    }

    private val callbacks = mutableListOf<AdvertisingSetCallback>()
    private var rotation: Job? = null

    @SuppressLint("MissingPermission")
    private suspend fun rotate(ids: Map<Long, UUID>) {
        stopAdvertising()
        val advertiser = adapter?.bluetoothLeAdvertiser ?: return
        val list = ids.values.toList()
        val cb = object : AdvertisingSetCallback() {
            override fun onAdvertisingSetStarted(set: AdvertisingSet?, txPower: Int, status: Int) {
                rotationSet = set
            }
        }
        callbacks.add(cb)
        advertiser.startAdvertisingSet(parameters, data(list[0]), null, null, null, cb)
        _state.update { it.copy(advertising = 1, rotating = true) }
        DiagLog.add("Bluetooth: el móvil no admite ${list.size} anuncios a la vez; se van turnando")
        rotation = scope.launch {
            var i = 0
            while (true) {
                delay(3_000)
                i = (i + 1) % list.size
                rotationSet?.setAdvertisingData(data(list[i]))
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopAdvertising() {
        rotation?.cancel()
        rotation = null
        val advertiser = adapter?.bluetoothLeAdvertiser
        callbacks.forEach {
            try {
                advertiser?.stopAdvertisingSet(it)
            } catch (_: Exception) {
            }
        }
        callbacks.clear()
        sets.clear()
        rotationSet = null
        _state.update { it.copy(advertising = 0, rotating = false) }
    }

    // ── scanning ────────────────────────────────────────────────────

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = heard(result)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach(::heard)
        override fun onScanFailed(errorCode: Int) {
            DiagLog.add("Bluetooth: falló la búsqueda (código $errorCode)")
            _state.update { it.copy(scanning = false) }
        }
    }

    private fun heard(result: ScanResult) {
        val uuids = result.scanRecord?.serviceUuids ?: return
        val friend = uuids.firstNotNullOfOrNull { uuidToFriend[it.uuid] } ?: return
        val now = System.currentTimeMillis()
        val k = filters.getOrPut(friend) { Kalman() }
        val first = friend !in _readings.value
        val smoothed = k.update(result.rssi.toDouble())
        _readings.update { it + (friend to Reading(friend, smoothed, now)) }
        if (first) DiagLog.add("Bluetooth: amigo $friend al alcance (${result.rssi} dBm)")
    }

    /** When the last scans started: Android ignores a 6th start within 30 s, silently, for a while. */
    private val scanStarts = ArrayDeque<Long>()
    private var pendingScan: Job? = null

    /**
     * A new scan (new IDs, or faster/slower). Not more than 4 starts in 30 s: past that Android stops giving results
     * without saying so (opening and closing the app a few times was enough), so the restart waits its turn.
     */
    private fun restartScan() {
        if (uuidToFriend.isEmpty()) return stopScan()
        val now = System.currentTimeMillis()
        while (scanStarts.isNotEmpty() && now - scanStarts.first() > 30_000) scanStarts.removeFirst()
        pendingScan?.cancel()
        pendingScan = null
        if (scanStarts.size >= 4) {
            val wait = scanStarts.first() + 30_500 - now
            pendingScan = scope.launch {
                delay(wait)
                pendingScan = null
                if (wanted) restartScan()
            }
            return
        }
        scanStarts.addLast(now)
        startScanNow()
    }

    @SuppressLint("MissingPermission")
    private fun startScanNow() {
        stopScan()
        val scanner = adapter?.bluetoothLeScanner ?: return
        if (uuidToFriend.isEmpty()) return
        // -- With filters: Android keeps scanning with the screen off only if there are filters
        val f = uuidToFriend.keys.map { ScanFilter.Builder().setServiceUuid(ParcelUuid(it)).build() }
        val settings = ScanSettings.Builder()
            .setScanMode(if (fast) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_BALANCED)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setReportDelay(0)
            .build()
        try {
            scanner.startScan(f, settings, scanCallback)
            _state.update { it.copy(scanning = true) }
        } catch (e: Exception) {
            DiagLog.add("Bluetooth: no se pudo buscar (${e.javaClass.simpleName})")
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: Exception) {
        }
        _state.update { it.copy(scanning = false) }
    }

    /** 1-D Kalman filter for RSSI: steady when still, follows when someone walks (K-Radar.md phase 6). */
    private class Kalman(private val q: Double = 1.5, private val r: Double = 16.0) {
        private var x = Double.NaN
        private var p = 1.0

        fun update(z: Double): Double {
            if (x.isNaN()) {
                x = z
                p = r
                return x
            }
            p += q
            val k = p / (p + r)
            x += k * (z - x)
            p *= (1 - k)
            return x
        }
    }
}
