package net.kobayashi82.radar

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.kobayashi82.radar.update.Release
import net.kobayashi82.radar.update.Updater

enum class Screen { Main, Settings, Radar }

/** This phone's last fix (also used by the radar, fresher than what the server has). */
data class Fix(val lat: Double, val lon: Double, val accuracyM: Double, val at: Long)

data class UiState(
    val registered: Boolean = false,
    val screen: Screen = Screen.Main,
    val busy: Boolean = false,
    val friends: List<Friend> = emptyList(),
    val friendsLoaded: Boolean = false,
    val settings: Settings? = null,
    val invite: Invite? = null,
    /** Location permission granted (null: not checked yet). */
    val locationAllowed: Boolean? = null,
    /** The last position this phone sent, and what the server said (unix ms; mode). */
    val sentAt: Long? = null,
    val mode: String? = null,
    val locationProblem: String? = null,
    val myFix: Fix? = null,
    /** The radar: who is shown (empty = everyone) and their last positions. */
    val radarIds: Set<Long> = emptySet(),
    val radarFriends: List<FriendPosition> = emptyList(),
    /** A message for the snackbar, shown once. */
    val message: String? = null,
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    private val api = Api { store.token }
    private val locator = Locator(app)
    private var reporting: Job? = null
    private var precise = false
    private var radarPolling: Job? = null

    private val _ui = MutableStateFlow(UiState(registered = store.token != null))
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    init {
        if (store.token != null) refresh()
    }

    // ── account ─────────────────────────────────────────────────────

    /**
     * Registers this phone. [code] is a friend's invite (8 characters, pairs with them right away) or, for the very
     * first user, the server's registration secret (much longer).
     */
    fun register(name: String, code: String) = run {
        val clean = code.trim()
        val isInvite = clean.replace("-", "").replace(" ", "").length <= 10
        val account = api.register(name.trim(), if (isInvite) clean else null, if (isInvite) null else clean)
        store.saveAccount(account.userId, account.token, account.ntfyTopic)
        _ui.update { it.copy(registered = true) }
        loadAll()
        stopReporting()
        startReporting()
    }

    fun refresh() = run { loadAll() }

    private suspend fun loadAll() {
        val friends = api.friends()
        val settings = api.settings()
        _ui.update { it.copy(friends = friends, friendsLoaded = true, settings = settings) }
    }

    // ── friends ─────────────────────────────────────────────────────

    fun createInvite() = run {
        val invite = api.createInvite()
        _ui.update { it.copy(invite = invite) }
    }

    fun closeInvite() = _ui.update { it.copy(invite = null) }

    fun acceptInvite(code: String, done: () -> Unit) = run {
        val name = api.acceptInvite(code)
        done()
        say("Ya estás emparejado con $name")
        loadAll()
    }

    fun unpair(friend: Friend) = run {
        api.unpair(friend.id)
        say("${friend.name} y tú ya no os veis")
        loadAll()
    }

    // ── position (while the app is open; in the background from phase 4) ──

    fun permissionChanged() = _ui.update { it.copy(locationAllowed = locator.hasPermission()) }

    /** On resume: report now and then every interval the server asks for (at most FOREGROUND_REPORT_MAX_S). */
    fun startReporting() {
        permissionChanged()
        if (reporting?.isActive == true) return
        reporting = viewModelScope.launch {
            while (true) {
                val wait = reportOnce()
                delay(wait * 1000L)
            }
        }
    }

    fun stopReporting() {
        reporting?.cancel()
        reporting = null
    }

    /** Sends one position; returns the seconds until the next one. */
    private suspend fun reportOnce(): Int {
        val ui = _ui.value
        if (!ui.registered || !locator.hasPermission()) return Config.FOREGROUND_REPORT_MAX_S
        if (ui.settings?.ghost == true) return Config.FOREGROUND_REPORT_MAX_S
        val fix = locator.current(precise)
        if (fix == null) {
            _ui.update { it.copy(locationProblem = "No se pudo saber dónde estás: ¿está activada la ubicación?") }
            return 30
        }
        return try {
            val r = api.sendLocation(fix.latitude, fix.longitude, fix.accuracy)
            val myFix = Fix(fix.latitude, fix.longitude, fix.accuracy.toDouble(), System.currentTimeMillis())
            // -- On the radar with someone within 1 km: GPS, whatever the mode (K-Radar.md §5.4)
            val radarNear = _ui.value.screen == Screen.Radar && _ui.value.radarFriends.any {
                Geo.distanceM(myFix.lat, myFix.lon, it.lat, it.lon) < 1000
            }
            precise = r.highAccuracy || radarNear
            _ui.update { it.copy(sentAt = System.currentTimeMillis(), mode = r.mode, locationProblem = null, myFix = myFix) }
            r.alerts.forEach { say("${it.name} está cerca (~${it.distanceM.toInt()} m)") }
            loadAll()
            val cap = if (_ui.value.screen == Screen.Radar) Config.RADAR_REPORT_MAX_S else Config.FOREGROUND_REPORT_MAX_S
            r.intervalS.coerceAtMost(cap)
        } catch (e: ApiException) {
            if (e.status == 401) {
                store.clearAccount()
                _ui.update { UiState(registered = false, message = e.message) }
            } else {
                _ui.update { it.copy(locationProblem = e.message) }
            }
            30
        } catch (e: Exception) {
            _ui.update { it.copy(locationProblem = "Error enviando tu posición") }
            30
        }
    }

    // ── settings ────────────────────────────────────────────────────

    fun setGhost(on: Boolean) = run {
        val s = api.updateSettings(ghost = on)
        _ui.update { it.copy(settings = s, sentAt = if (on) null else it.sentAt, mode = null) }
        // -- Back from ghost: send the position now
        if (!on) {
            stopReporting()
            startReporting()
        }
    }

    fun rename(name: String) = run {
        val s = api.updateSettings(name = name.trim())
        _ui.update { it.copy(settings = s) }
        say("Nombre cambiado")
    }

    fun go(screen: Screen) {
        if (screen != Screen.Radar) stopRadar()
        _ui.update { it.copy(screen = screen) }
    }

    // ── radar (K-Radar.md §5.4) ─────────────────────────────────────

    /** Opens the radar on these friends (empty = all): a fresh fix of mine now, and their positions every few seconds. */
    fun openRadar(ids: Set<Long>) {
        _ui.update { it.copy(screen = Screen.Radar, radarIds = ids) }
        stopReporting()
        startReporting()
        startRadar()
    }

    fun setRadarIds(ids: Set<Long>) {
        _ui.update { it.copy(radarIds = ids) }
        viewModelScope.launch { pollRadarOnce() }
    }

    fun startRadar() {
        if (_ui.value.screen != Screen.Radar || radarPolling?.isActive == true) return
        radarPolling = viewModelScope.launch {
            while (true) {
                pollRadarOnce()
                delay(Config.RADAR_POLL_S * 1000L)
            }
        }
    }

    fun stopRadar() {
        radarPolling?.cancel()
        radarPolling = null
    }

    private suspend fun pollRadarOnce() {
        try {
            val list = api.radar(_ui.value.radarIds)
            _ui.update { it.copy(radarFriends = list) }
        } catch (e: ApiException) {
            if (e.status != 0) say(e.message ?: "Error")
        }
    }

    // ── updates ─────────────────────────────────────────────────────

    /** On start and on resume: at most every few hours, unless [force] (the button in Settings). */
    fun checkUpdate(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - store.lastUpdateCheck < Config.UPDATE_CHECK_EVERY_MS) return
        viewModelScope.launch {
            try {
                val release = Updater.check()
                store.lastUpdateCheck = now
                if (force && release == null) say("Tienes la última versión (${BuildConfig.VERSION_NAME})")
            } catch (e: Exception) {
                if (force) say("No se pudo comprobar si hay versión nueva")
            }
        }
    }

    /** In the ViewModel's scope: the download goes on if the screen turns. */
    fun installUpdate(release: Release) {
        viewModelScope.launch { Updater.install(getApplication(), release) }
    }

    // ── helpers ─────────────────────────────────────────────────────

    fun say(text: String) = _ui.update { it.copy(message = text) }
    fun messageShown() = _ui.update { it.copy(message = null) }

    /** Runs a server call with the busy flag; errors go to the snackbar. A revoked token logs this phone out. */
    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch {
            _ui.update { it.copy(busy = true) }
            try {
                block()
            } catch (e: ApiException) {
                if (e.status == 401 && store.token != null) {
                    store.clearAccount()
                    _ui.update { UiState(registered = false, message = e.message) }
                } else {
                    say(e.message ?: "Error")
                }
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }
}
