<div align="center">

# 📡 K-Radar

**A radar on your phone to see where your friends are.**

An arrow tells you which way each one is and how far, whether they're in your neighbourhood or in another country;<br>
and when one of them gets close, it lets you know. All on your own server, using as little battery as possible.

In development

[Español](README.md) · **English**

</div>

K-Radar is an Android app with its own self-hosted server. Paired phones share their location in the background,
but only when it's needed: if you're far from everyone, the phone sleeps inside a geofence and sends nothing until
it leaves it. The closer you are, the finer it gets, and for the last few metres it uses Bluetooth.

## What it does

- **Radar at any distance.** Pick one or more friends and see an arrow for each with their distance, oriented
  with the phone's compass. It works the same from Málaga to London as on the same street.
- **Nearby alert.** It alerts you when someone comes within a radius (300 m) and doesn't alert about that person
  again until they've moved well away (1 km).
- **Battery first.** Three modes depending on the distance to the nearest friend:
  - **Far** (over 1 km) → dynamic geofences computed by the server; the phone sleeps.
  - **Near** (300 m – 1 km) → one location per minute.
  - **Close** (under 300 m) → every few seconds, plus Bluetooth.
- **The last few metres over Bluetooth.** Each pair advertises an ID that changes every 10 minutes, so no
  outsider can track anyone.
- **Privacy.** Pairing is always mutual (code or QR), ghost mode to stop sharing, a "who can see me" screen and
  no history: the server only keeps the latest location.

## Requirements

- Android 10 or later, with Google Play Services.
- Your own VPS, on 24/7, with HTTPS (Caddy).

## Technology

- **App**: Kotlin and Jetpack Compose, with Google Play Services location and geofencing and a foreground service.
- **Server**: Python with FastAPI and SQLite, as an OpenRC service on Alpine behind Caddy.
- **Phone notifications**: self-hosted ntfy on the same VPS.

## Status

In development. The full specification and phases (in Spanish) are in [K-Radar.md](K-Radar.md).

- **Get the app**: [radar.kobayashi82.net/app](https://radar.kobayashi82.net/app/). It updates itself afterwards.
- **Layout**: `server/` (FastAPI; `server\desplegar.ps1` uploads it to the VPS) and `app/`
  (Android; `app\compilar.ps1 -Publicar` builds and publishes).
