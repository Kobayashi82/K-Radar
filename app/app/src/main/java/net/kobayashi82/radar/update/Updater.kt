package net.kobayashi82.radar.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import net.kobayashi82.radar.BuildConfig
import net.kobayashi82.radar.Config
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** A published version (version.json, written by app/compilar.ps1 -Publicar). */
data class Release(val version: String, val code: Int, val size: Long)

sealed interface UpdateState {
    data object Idle : UpdateState
    data class Available(val release: Release) : UpdateState
    data class Downloading(val release: Release, val progress: Float) : UpdateState
    /** Handed to the system installer: Android asks the user to confirm. */
    data object Installing : UpdateState
    data class Failed(val message: String) : UpdateState
}

/**
 * In-app updates from radar.<domain>/app: checks version.json, downloads the APK and hands it to the system
 * installer (PackageInstaller session), which asks the user. Android only accepts it if it is signed with the same key
 * and has a higher versionCode.
 */
object Updater {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state

    /** The release being installed: back to «available» if the user cancels the installer. */
    private var installing: Release? = null

    /** The last installer session: abandoned when a new one starts (closing its screen may leave it hanging). */
    private var lastSession = -1

    /** What «Actualizar» installs: the release on offer, or the one left half-way. */
    fun pending(): Release? = when (val s = _state.value) {
        is UpdateState.Available -> s.release
        UpdateState.Installing -> installing
        else -> null
    }

    /**
     * Back in the app while «installing»: if the installer's screen was closed without an answer (it happens: Android
     * then never tells us), offer «Actualizar» again instead of waiting forever. If it is really installing, the app is
     * about to be replaced anyway.
     */
    fun resumed() {
        val release = installing ?: return
        if (_state.value == UpdateState.Installing) _state.value = UpdateState.Available(release)
    }

    /** Returns the newer release, or null if this one is the latest. Throws if the server can't be reached. */
    suspend fun check(): Release? = withContext(Dispatchers.IO) {
        val c = URL(Config.UPDATE_INFO_URL).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = Config.HTTP_CONNECT_TIMEOUT_MS
            c.readTimeout = Config.HTTP_READ_TIMEOUT_MS
            c.useCaches = false
            if (c.responseCode != 200) throw Exception("HTTP ${c.responseCode}")
            val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val release = Release(j.getString("version"), j.getInt("code"), j.optLong("size"))
            if (release.code > BuildConfig.VERSION_CODE) release else null
        } finally {
            c.disconnect()
        }
    }.also { release ->
        val current = _state.value
        if (current is UpdateState.Idle || current is UpdateState.Available || current is UpdateState.Failed) {
            _state.value = if (release != null) UpdateState.Available(release) else UpdateState.Idle
        }
    }

    /** Android 8+ asks once whether K-Radar may install apps. */
    fun mayInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    fun permissionIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

    suspend fun install(context: Context, release: Release) {
        val app = context.applicationContext
        installing = release
        _state.value = UpdateState.Downloading(release, 0f)
        val installer = app.packageManager.packageInstaller
        if (lastSession >= 0) {
            try { installer.abandonSession(lastSession) } catch (_: Exception) {}
            lastSession = -1
        }
        var sessionId = -1
        try {
            withContext(Dispatchers.IO) {
                val c = URL(Config.UPDATE_APK_URL).openConnection() as HttpURLConnection
                c.connectTimeout = Config.HTTP_CONNECT_TIMEOUT_MS
                c.readTimeout = 60_000
                try {
                    if (c.responseCode != 200) throw Exception("HTTP ${c.responseCode}")
                    val length = c.contentLengthLong.takeIf { it > 0 } ?: release.size
                    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                        setAppPackageName(app.packageName)
                        if (length > 0) setSize(length)
                        if (Build.VERSION.SDK_INT >= 31) {
                            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                        }
                    }
                    sessionId = installer.createSession(params)
                    lastSession = sessionId
                    installer.openSession(sessionId).use { session ->
                        c.inputStream.use { input ->
                            session.openWrite("K-Radar.apk", 0, if (length > 0) length else -1).use { out ->
                                val buffer = ByteArray(64 * 1024)
                                var done = 0L
                                while (true) {
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    out.write(buffer, 0, n)
                                    done += n
                                    if (length > 0) _state.value = UpdateState.Downloading(release, done.toFloat() / length)
                                }
                                session.fsync(out)
                            }
                        }
                        // -- The installer adds its answer to the intent: it must be mutable (Android 12+).
                        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                            (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                        val answer = PendingIntent.getBroadcast(
                            app, 0, Intent(app, InstallReceiver::class.java).setPackage(app.packageName), flags,
                        )
                        session.commit(answer.intentSender)
                    }
                } finally {
                    c.disconnect()
                }
            }
            _state.value = UpdateState.Installing
        } catch (e: Exception) {
            if (sessionId >= 0) try { installer.abandonSession(sessionId) } catch (_: Exception) {}
            _state.value = UpdateState.Failed("No se pudo descargar la actualización (${e.message})")
        }
    }

    internal fun finished(ok: Boolean, message: String?) {
        val release = installing
        installing = null
        _state.value = when {
            ok -> UpdateState.Idle
            message != null -> UpdateState.Failed(message)
            release != null -> UpdateState.Available(release)
            else -> UpdateState.Idle
        }
    }

    fun dismissError() {
        if (_state.value is UpdateState.Failed) _state.value = UpdateState.Idle
    }
}
