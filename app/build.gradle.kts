plugins {
    id("com.android.application") version "9.4.1" apply false
    // -- AGP 9 compiles Kotlin by itself; this pins the Kotlin version it uses (it must match the Compose plugin's).
    id("org.jetbrains.kotlin.android") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}
