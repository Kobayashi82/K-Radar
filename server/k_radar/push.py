"""Pushes to the phones through ntfy (K-Radar.md §2): each phone listens to its own topic (devices.ntfy_topic) from
its foreground service. Messages are small JSON objects:

    {"t": "wake"}                                   report your position now (one fix)
    {"t": "radar", "until": <unix s>}               someone has the radar open: CLOSE mode until then
    {"t": "alert", "name": "Ana", "distance_m": 120, "kind": "near", "threshold_m": 300}
                                                    an alert rule fired (near: nearer than threshold; far: farther)
    {"t": "group", "group": "Trabajo", "by": "Koba"}  someone asks me to join a group (accept in the app)
    {"t": "car", "name": "Scénic", "distance_m": 2300, "lat": 36.7, "lon": -4.4}
                                                    my car is moving without me (distance_m null: I could not be found)

Without a token in the settings nothing is sent, and each phone hears about things on its own report.
"""

import json
import logging
import sqlite3
import urllib.request

from . import config, db

log = logging.getLogger("k_radar.push")


def available() -> bool:
    return bool(config.NTFY_TOKEN)


def _topics(user_ids: list[int]) -> dict[int, str]:
    if not user_ids:
        return {}
    conn: sqlite3.Connection = db.connect()
    try:
        marks = ",".join("?" * len(user_ids))
        rows = conn.execute(f"SELECT user_id, ntfy_topic FROM devices WHERE user_id IN ({marks})", user_ids)
        return {r["user_id"]: r["ntfy_topic"] for r in rows}
    finally:
        conn.close()


def send(user_ids: list[int], message: dict) -> None:
    if not available():
        return
    body = json.dumps(message).encode()
    for uid, topic in _topics(user_ids).items():
        req = urllib.request.Request(
            f"{config.NTFY_URL}/{topic}", data=body, method="POST",
            headers={"Authorization": f"Bearer {config.NTFY_TOKEN}"},
        )
        try:
            with urllib.request.urlopen(req, timeout=5) as r:
                r.read()
        except Exception as e:  # noqa: BLE001 - a push that fails must never break the request
            log.warning("push %s to user %d failed: %s", message.get("t"), uid, e)


def wake(user_ids: list[int]) -> None:
    """Asks these phones to report their position now."""
    send(user_ids, {"t": "wake"})


def radar(user_ids: list[int], until: int) -> None:
    """Someone has the radar open on these phones: CLOSE until `until`."""
    send(user_ids, {"t": "radar", "until": until})


def alert(user_id: int, about_name: str, distance_m: float, kind: str = "near", threshold_m: float = 300) -> None:
    """«<about_name> está a menos de X» (or «a más de X») to this phone."""
    send([user_id], {"t": "alert", "name": about_name, "distance_m": round(distance_m), "kind": kind,
                     "threshold_m": round(threshold_m)})


def group_request(user_ids: list[int], group_name: str, by_name: str) -> None:
    """«<by_name> te añade a «<group_name>»»: they accept or refuse in the app."""
    send(user_ids, {"t": "group", "group": group_name, "by": by_name})


def car(user_id: int, name: str, distance_m: float | None, lat: float, lon: float) -> None:
    """«<name> se está moviendo sin ti» to the owner's phone."""
    send([user_id], {"t": "car", "name": name, "distance_m": None if distance_m is None else round(distance_m),
                     "lat": round(lat, 5), "lon": round(lon, 5)})
