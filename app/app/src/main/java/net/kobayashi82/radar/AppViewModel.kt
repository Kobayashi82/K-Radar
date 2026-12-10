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

/** Main is the radar (the home); People, the list of everyone by group. */
enum class Screen { Main, People, Alerts, Settings, Setup, Diagnostics, Find }

/** Who the radar shows: everyone, one group, those in no group («Otros») or one person. */
data class RadarFilter(val kind: Kind = Kind.All, val id: Long? = null) {
    enum class Kind { All, Group, Others, Person }

    /** As kept in [Store.radarFilter]. */
    fun encode(): String = when (kind) {
        Kind.All -> "all"
        Kind.Others -> "others"
        Kind.Group -> "group:$id"
        Kind.Person -> "person:$id"
    }

    companion object {
        fun decode(s: String): RadarFilter {
            val id = s.substringAfter(':', "").toLongOrNull()
            return when {
                s == "others" -> RadarFilter(Kind.Others)
                s.startsWith("group:") && id != null -> RadarFilter(Kind.Group, id)
                s.startsWith("person:") && id != null -> RadarFilter(Kind.Person, id)
                else -> RadarFilter()
            }
        }
    }
}

/** The home shows the radar or the list of those in the filter (where they are taken off the radar or put back). */
enum class RadarView { Radar, List }

/** This phone's last fix (also used by the radar, fresher than what the server has). */
data class Fix(val lat: Double, val lon: Double, val accuracyM: Double, val at: Long)

data class UiState(
    val registered: Boolean = false,
    val screen: Screen = Screen.Main,
    val busy: Boolean = false,
    val friends: List<Friend> = emptyList(),
    val friendsLoaded: Boolean = false,
    val groups: List<Group> = emptyList(),
    /** Groups someone asks me to join. */
    val requests: List<GroupRequest> = emptyList(),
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
    /** The radar: who is shown (the filter; [radarIds] null = everyone) and their last positions. */
    val radarFilter: RadarFilter = RadarFilter(),
    val radarIds: Set<Long>? = null,
    val radarFriends: List<FriendPosition> = emptyList(),
    /** Taken off the radar by hand (still in the list); the reach set by hand (null = fitted); radar or list. */
    val radarHidden: Set<Long> = emptySet(),
    /** Colours I chose for people (friend id → #RRGGBB). */
    val friendColors: Map<Long, String> = emptyMap(),
    val radarRange: Double? = null,
    val radarView: RadarView = RadarView.Radar,
    /** Sections of Personas that are open (the rest folded), remembered. */
    val peopleOpen: Set<String> = emptySet(),
    /** Personas as one list of everyone by name, instead of by groups. */
    val peopleByName: Boolean = false,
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

    private val _ui = MutableStateFlow(
        UiState(
            registered = store.token != null, setupHintHidden = store.setupHintHidden,
            radarFilter = RadarFilter.decode(store.radarFilter), radarHidden = store.radarHidden,
            friendColors = store.friendColors,
            radarRange = store.radarRange.takeIf { it > 0 },
            radarView = if (store.radarView == "list") RadarView.List else RadarView.Radar,
            peopleOpen = store.peopleOpen, peopleByName = store.peopleByName,
        ),
    )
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
        val requests = api.groupRequests()
        _ui.update {
            // -- A remembered group or person that is gone: back to everyone
            val f = it.radarFilter
            val gone = (f.kind == RadarFilter.Kind.Group && groups.none { g -> g.id == f.id }) ||
                (f.kind == RadarFilter.Kind.Person && friends.none { p -> p.id == f.id })
            val filter = if (gone) RadarFilter().also { store.radarFilter = it.encode() } else f
            it.copy(friends = friends, friendsLoaded = true, settings = settings, groups = groups, rules = rules,
                requests = requests, radarFilter = filter, radarIds = idsFor(filter, friends))
        }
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

    /** Name, icon, colour or theft alert of my car (only what is not null changes). */
    fun editTracker(friend: Friend, name: String? = null, icon: String? = null, color: String? = null, watch: Boolean? = null) = run {
        api.editTracker(friend.id, name, icon, color, watch)
        if (watch != null) say(if (watch) "Te avisaré si ${friend.name} se mueve sin ti" else "Vigilancia de ${friend.name} apagada")
        loadAll()
    }

    /** A person's colour on this phone (null: back to their fixed one). */
    fun setFriendColor(id: Long, hex: String?) {
        val colors = if (hex == null) _ui.value.friendColors - id else _ui.value.friendColors + (id to hex)
        store.friendColors = colors
        _ui.update { it.copy(friendColors = colors) }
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

    /** A new group with just me; then [onMade] (to add people to it). */
    fun createGroup(name: String, onMade: (Group) -> Unit) = run {
        val g = api.createGroup(name)
        loadAll()
        onMade(g)
    }

    fun addMembers(group: Group, ids: Collection<Long>) = run {
        api.addMembers(group.id, ids)
        say(if (ids.size == 1) "Le ha llegado la invitación a «${group.name}»" else "Les ha llegado la invitación a «${group.name}»")
        loadAll()
    }

    fun answerRequest(r: GroupRequest, accept: Boolean) = run {
        api.answerGroupRequest(r.groupId, accept)
        if (accept) say("Ya estás en «${r.groupName}»")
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
        say("Lo tienes en Ajustes, en «Con la app cerrada»")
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

    /** Where «Volver» goes: the screens on the way here (the radar, at the bottom, is not kept). */
    private val history = ArrayDeque<Screen>()

    fun go(screen: Screen) {
        val from = _ui.value.screen
        if (screen == Screen.Main) history.clear()
        else if (screen != from) {
            history.remove(screen)
            if (from != Screen.Main) history.addLast(from)
        }
        show(screen)
    }

    /** Back to the screen this one was opened from (the radar if none). */
    fun back() = show(history.removeLastOrNull() ?: Screen.Main)

    private fun show(screen: Screen) {
        if (screen != Screen.Main && screen != Screen.Find) stopRadar()
        _ui.update { it.copy(screen = screen) }
        if (screen == Screen.Main) startRadar()
    }

    /** «Buscar» a friend heard over Bluetooth: turn around and watch the signal. */
    fun openFind(friendId: Long) {
        _ui.update { it.copy(findId = friendId) }
        go(Screen.Find)
        startRadar()
    }

    // ── radar (K-Radar.md §5.4) ─────────────────────────────────────

    private fun idsFor(f: RadarFilter, friends: List<Friend>): Set<Long>? = when (f.kind) {
        // -- «Todos» is people: the car shows with its group or on its own
        RadarFilter.Kind.All -> if (friends.none { it.tracker != null }) null
        else friends.filter { it.tracker == null }.map { it.id }.toSet()
        RadarFilter.Kind.Group -> friends.filter { f.id in it.groups }.map { it.id }.toSet()
        RadarFilter.Kind.Others -> friends.filter { it.groups.isEmpty() }.map { it.id }.toSet()
        RadarFilter.Kind.Person -> setOfNotNull(f.id)
    }

    /** Who the radar shows; from the list, one person ([RadarFilter.Kind.Person]) opens the radar on them. */
    fun setRadarFilter(f: RadarFilter) {
        store.radarFilter = f.encode()
        _ui.update { it.copy(radarFilter = f, radarIds = idsFor(f, it.friends)) }
        if (_ui.value.screen != Screen.Main) go(Screen.Main)
        viewModelScope.launch { pollRadarOnce() }
    }

    /** Off the radar ([hidden]) or back on it; the list still shows them. */
    fun setOnRadar(id: Long, on: Boolean) {
        val hidden = if (on) _ui.value.radarHidden - id else _ui.value.radarHidden + id
        store.radarHidden = hidden
        _ui.update { it.copy(radarHidden = hidden) }
    }

    fun showAllOnRadar(ids: Collection<Long>) {
        val hidden = _ui.value.radarHidden - ids.toSet()
        store.radarHidden = hidden
        _ui.update { it.copy(radarHidden = hidden) }
    }

    /** The reach set by hand, or null to fit whoever is shown. */
    fun setRadarRange(m: Double?) {
        store.radarRange = m ?: 0.0
        _ui.update { it.copy(radarRange = m) }
    }

    fun setPeopleByName(on: Boolean) {
        store.peopleByName = on
        _ui.update { it.copy(peopleByName = on) }
    }

    fun togglePeopleSection(key: String) {
        val open = _ui.value.peopleOpen.let { if (key in it) it - key else it + key }
        store.peopleOpen = open
        _ui.update { it.copy(peopleOpen = open) }
    }

    fun setRadarView(v: RadarView) {
        store.radarView = if (v == RadarView.List) "list" else "radar"
        _ui.update { it.copy(radarView = v) }
    }

    fun startRadar() {
        if (_ui.value.screen != Screen.Main && _ui.value.screen != Screen.Find) return
        if (store.token == null) return
        Ble.setFast(true)
        if (radarPolling?.isActive == true) return
        radarPolling = viewModelScope.launch {
            var openSent = 0L
            var openEvery = 60_000L
            var retries = 0
            while (true) {
                val now = System.currentTimeMillis()
                // -- Every minute: the server wakes the friends as needed (§5.4); within 1 km, we go CLOSE too. If
                // -- someone was only woken (their last position was far), ask again soon: once they report from
                // -- nearby they go CLOSE and their Bluetooth turns on without waiting a whole minute.
                if (now - openSent >= openEvery) {
                    openSent = now
                    val ids = _ui.value.radarIds
                    if (ids == null || ids.isNotEmpty()) try {
                        if (api.radarOpen(ids ?: emptySet())) retries = 3
                    } catch (_: ApiException) {}
                    openEvery = if (retries-- > 0) 20_000L else 60_000L
                }
                pollRadarOnce()
                val fix = _ui.value.myFix
                // -- (not for a tracker: the car parked by the door would keep the GPS on)
                val trackers = _ui.value.friends.filter { it.tracker != null }.map { it.id }.toSet()
                if (fix != null && _ui.value.radarFriends.any { it.id !in trackers && Geo.distanceM(fix.lat, fix.lon, it.lat, it.lon) < 1000 }) {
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
        val ids = _ui.value.radarIds
        if (ids != null && ids.isEmpty()) {
            _ui.update { it.copy(radarFriends = emptyList()) }
            return
        }
        try {
            val list = api.radar(ids ?: emptySet())
            _ui.update { it.copy(radarFriends = list) }
        } catch (e: ApiException) {
            if (e.status != 0) say(e.message ?: "Error")
        }
    }

    // ── updates ─────────────────────────────────────────────────────

    private var updateLoop: Job? = null

    /** While the app is in front: a check every [Config.UPDATE_CHECK_EVERY_MS] too, not only on opening it. */
    fun watchUpdates(on: Boolean) {
        updateLoop?.cancel()
        updateLoop = if (!on) null else viewModelScope.launch {
            while (true) {
                checkUpdate()
                delay(Config.UPDATE_CHECK_EVERY_MS)
            }
        }
    }

    /** On opening the app and every so often while open: at most every 15 min, unless [force] (the button in Settings). */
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
