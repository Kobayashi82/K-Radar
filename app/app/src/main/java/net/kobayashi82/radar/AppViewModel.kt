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
import net.kobayashi82.radar.ble.Ble
import net.kobayashi82.radar.tracker.Tracker
import net.kobayashi82.radar.update.Release
import net.kobayashi82.radar.update.Updater

enum class Screen { Main, Settings, Radar, Setup, Diagnostics, Find }

/** This phone's last fix (also used by the radar, fresher than what the server has). */
data class Fix(val lat: Double, val lon: Double, val accuracyM: Double, val at: Long)

data class UiState(
    val registered: Boolean = false,
    val screen: Screen = Screen.Main,
    val busy: Boolean = false,
    val friends: List<Friend> = emptyList(),
    val friendsLoaded: Boolean = false,
    val groups: List<Group> = emptyList(),
    /** My alert rules (phase 7). */
    val rules: List<AlertRule> = emptyList(),
    /** «Haz que funcione con la app cerrada» closed with «No mostrar más» (it comes back if something essential goes). */
    val setupHintHidden: Boolean = false,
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
    val tracker: Tracker.Status = Tracker.Status(),
    /** Friends heard over Bluetooth now, and how Bluetooth is doing (phase 6). */
    val ble: Map<Long, Ble.Reading> = emptyMap(),
    val bleState: Ble.State = Ble.State(),
    /** A code that came in a link (radar.<dominio>/i/<código>), waiting to be used. */
    val pendingCode: String? = null,
    /** «Pasar a otro móvil»: the code for the new phone. */
    val transfer: Invite? = null,
    /** «Buscar»: the friend being looked for. */
    val findId: Long? = null,
    /** A message for the snackbar, shown once. */
    val message: String? = null,
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    private val api = Api { store.token }
    private val locator = Locator(app)
    private var radarPolling: Job? = null

    private val _ui = MutableStateFlow(UiState(registered = store.token != null, setupHintHidden = store.setupHintHidden))
    val ui: StateFlow<UiState> = _ui.asStateFlow()

    init {
        Tracker.init(app)
        viewModelScope.launch { Ble.readings.collect { r -> _ui.update { it.copy(ble = r) } } }
        viewModelScope.launch { Ble.state.collect { s -> _ui.update { it.copy(bleState = s) } } }
        viewModelScope.launch {
            var lastSent: Long? = null
            Tracker.status.collect { t ->
                _ui.update { it.copy(sentAt = t.sentAt, mode = t.mode, locationProblem = t.problem, myFix = t.fix, tracker = t) }
                // -- A new position sent: the distances in the list changed
                if (t.sentAt != lastSent && lastSent != null && _ui.value.registered) {
                    try { loadAll() } catch (_: Exception) {}
                }
                lastSent = t.sentAt
            }
        }
    }

    // ── account ─────────────────────────────────────────────────────

    /**
     * Registers this phone. [code] is an invite (5 digits: pairs with whoever gave it, or joins their group), the
     * transfer code from another phone (8 characters) or, for the very first user, the server's secret (much longer).
     */
    fun register(name: String, code: String) = run {
        val clean = code.trim()
        val isInvite = clean.replace("-", "").replace(" ", "").length <= 10
        val account = api.register(name.trim(), if (isInvite) clean else null, if (isInvite) null else clean)
        store.saveAccount(account.userId, account.token, account.ntfyTopic)
        _ui.update { it.copy(registered = true, pendingCode = null) }
        when {
            account.moved -> say("Cuenta recuperada: tus amigos siguen aquí")
            account.groupName != null -> say("Ya estás en «${account.groupName}»")
        }
        loadAll()
        permissionChanged()
    }

    fun refresh() = run { loadAll() }

    private suspend fun loadAll() {
        val friends = api.friends()
        val settings = api.settings()
        val groups = api.groups()
        val rules = api.alertRules()
        _ui.update { it.copy(friends = friends, friendsLoaded = true, settings = settings, groups = groups, rules = rules) }
        if (store.ghost != settings.ghost) {
            store.ghost = settings.ghost
            if (settings.ghost) Tracker.stop(getApplication()) else Tracker.ensureRunning(getApplication())
        }
    }

    // ── friends ─────────────────────────────────────────────────────

    /** To pair with me, to one of my groups ([groupId]) or to a new group ([newGroup], made now). */
    fun createInvite(groupId: Long? = null, newGroup: String? = null) = run {
        val invite = api.createInvite(groupId, newGroup)
        _ui.update { it.copy(invite = invite) }
        if (newGroup != null) loadAll()
    }

    fun closeInvite() = _ui.update { it.copy(invite = null) }

    /** An invite link opened the app: use the code. */
    fun openLink(code: String) = _ui.update { it.copy(pendingCode = code, screen = Screen.Main) }

    fun codeUsed() = _ui.update { it.copy(pendingCode = null) }

    fun createTransfer() = run {
        val t = api.createTransfer()
        _ui.update { it.copy(transfer = t) }
    }

    fun closeTransfer() = _ui.update { it.copy(transfer = null) }

    fun acceptInvite(code: String, done: () -> Unit) = run {
        val joined = api.acceptInvite(code)
        done()
        say(joined.groupName?.let { "Ya estás en «$it»" } ?: "Ya estás emparejado con ${joined.inviterName}")
        loadAll()
    }

    fun unpair(friend: Friend) = run {
        api.unpair(friend.id)
        say(if (friend.groups.isEmpty()) "${friend.name} y tú ya no os veis" else "Ya no estáis emparejados (seguís en un grupo)")
        loadAll()
    }

    // ── groups ──────────────────────────────────────────────────────

    fun renameGroup(group: Group, name: String) = run {
        api.editGroup(group.id, name = name)
        loadAll()
    }

    fun setOwnerOnly(group: Group, on: Boolean) = run {
        api.editGroup(group.id, ownerOnly = on)
        loadAll()
    }

    fun leaveGroup(group: Group) = run {
        api.removeMember(group.id, store.userId)
        say("Has salido de «${group.name}»")
        loadAll()
    }

    fun removeMember(group: Group, member: Member) = run {
        api.removeMember(group.id, member.id)
        say("${member.name} ya no está en «${group.name}»")
        loadAll()
    }

    fun deleteGroup(group: Group) = run {
        api.deleteGroup(group.id)
        say("Grupo «${group.name}» borrado")
        loadAll()
    }

    val myId: Long get() = store.userId

    // ── alert rules ─────────────────────────────────────────────────

    fun addRule(friendId: Long?, groupId: Long?, kind: String, distanceM: Double) = run {
        api.addAlertRule(friendId, groupId, kind, distanceM)
        _ui.update { it.copy(rules = api.alertRules()) }
    }

    fun deleteRule(rule: AlertRule) = run {
        api.deleteAlertRule(rule.id)
        _ui.update { it.copy(rules = api.alertRules()) }
    }

    fun hideSetupHint() {
        store.setupHintHidden = true
        _ui.update { it.copy(setupHintHidden = true) }
    }

    // ── position: the foreground service sends it (tracker/Tracker.kt); this only shows it ──

    fun permissionChanged() {
        _ui.update { it.copy(locationAllowed = locator.hasPermission()) }
        Tracker.ensureRunning(getApplication())
    }

    /** The app comes to the front: the service up, and a fresh position if the last one is old. */
    fun onResume() {
        permissionChanged()
        startRadar()
        val sent = Tracker.status.value.sentAt ?: 0
        if (store.token != null && System.currentTimeMillis() - sent > 60_000) Tracker.reportSoon(getApplication(), "app abierta")
        if (store.token != null) refresh()
    }

    // ── settings ────────────────────────────────────────────────────

    fun setGhost(on: Boolean) = run {
        val s = api.updateSettings(ghost = on)
        _ui.update { it.copy(settings = s) }
        store.ghost = on
        if (on) {
            Tracker.stop(getApplication())
        } else {
            // -- Back from ghost: the service again, and the position now
            Tracker.ensureRunning(getApplication())
            Tracker.reportSoon(getApplication(), "fin del modo fantasma")
        }
    }

    fun rename(name: String) = run {
        val s = api.updateSettings(name = name.trim())
        _ui.update { it.copy(settings = s) }
        say("Nombre cambiado")
    }

    fun go(screen: Screen) {
        if (screen != Screen.Radar && screen != Screen.Find) stopRadar()
        _ui.update { it.copy(screen = screen) }
    }

    /** «Buscar» a friend heard over Bluetooth: turn around and watch the signal. */
    fun openFind(friendId: Long) {
        _ui.update { it.copy(screen = Screen.Find, findId = friendId) }
        startRadar()
    }

    // ── radar (K-Radar.md §5.4) ─────────────────────────────────────

    /** Opens the radar on these friends (empty = all): a fresh fix of mine now, and their positions every few seconds. */
    fun openRadar(ids: Set<Long>) {
        _ui.update { it.copy(screen = Screen.Radar, radarIds = ids) }
        Tracker.reportSoon(getApplication(), "radar")
        startRadar()
    }

    fun setRadarIds(ids: Set<Long>) {
        _ui.update { it.copy(radarIds = ids) }
        viewModelScope.launch { pollRadarOnce() }
    }

    fun startRadar() {
        if (_ui.value.screen != Screen.Radar && _ui.value.screen != Screen.Find) return
        Ble.setFast(true)
        if (radarPolling?.isActive == true) return
        radarPolling = viewModelScope.launch {
            var openSent = 0L
            while (true) {
                val now = System.currentTimeMillis()
                // -- Every minute: the server wakes the friends as needed (§5.4); within 1 km, we go CLOSE too
                if (now - openSent >= 60_000) {
                    openSent = now
                    try { api.radarOpen(_ui.value.radarIds) } catch (_: ApiException) {}
                }
                pollRadarOnce()
                val fix = _ui.value.myFix
                if (fix != null && _ui.value.radarFriends.any { Geo.distanceM(fix.lat, fix.lon, it.lat, it.lon) < 1000 }) {
                    Tracker.boost(System.currentTimeMillis() + 75_000, "tu radar")
                }
                delay(Config.RADAR_POLL_S * 1000L)
            }
        }
    }

    fun stopRadar() {
        Ble.setFast(false)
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
                    Tracker.stop(getApplication())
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
