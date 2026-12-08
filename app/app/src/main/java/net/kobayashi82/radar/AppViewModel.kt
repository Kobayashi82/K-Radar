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

enum class Screen { Main, Settings }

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
    /** A message for the snackbar, shown once. */
    val message: String? = null,
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    private val api = Api { store.token }
    private val locator = Locator(app)
    private var reporting: Job? = null
    private var precise = false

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
            precise = r.highAccuracy
            _ui.update { it.copy(sentAt = System.currentTimeMillis(), mode = r.mode, locationProblem = null) }
            r.alerts.forEach { say("${it.name} está cerca (~${it.distanceM.toInt()} m)") }
            loadAll()
            r.intervalS.coerceAtMost(Config.FOREGROUND_REPORT_MAX_S)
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

    fun go(screen: Screen) = _ui.update { it.copy(screen = screen) }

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
