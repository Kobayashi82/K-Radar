package net.kobayashi82.radar

/** Every URL, interval and threshold of the app, in one place. */
object Config {
    const val SERVER_URL = "https://radar.kobayashi82.net"

    // -- Updates: published by app/compilar.ps1 -Publicar
    const val UPDATE_INFO_URL = "$SERVER_URL/app/version.json"
    const val UPDATE_APK_URL = "$SERVER_URL/app/K-Radar.apk"
    const val UPDATE_CHECK_EVERY_MS = 6L * 60 * 60 * 1000

    /** While the app is open it reports at least this often (the server may ask for more: NEAR, CLOSE). */
    const val FOREGROUND_REPORT_MAX_S = 60

    const val HTTP_CONNECT_TIMEOUT_MS = 15_000
    const val HTTP_READ_TIMEOUT_MS = 30_000
}
