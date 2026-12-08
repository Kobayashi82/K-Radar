"""Pushes to the phones (K-Radar.md §2): «report now» and proximity alerts. Through ntfy in phase 4; until then,
nothing is sent: the app reports on its own interval and gets its alerts in the answer to /location."""

import logging

log = logging.getLogger("k_radar.push")


def available() -> bool:
    """Whether alerts can reach a phone now (otherwise each one hears about it on its own report)."""
    return False


def wake(user_ids: list[int]) -> None:
    """Asks these phones to report their position now."""
    if user_ids:
        log.debug("wake %d phones (no push yet)", len(user_ids))


def alert(user_id: int, about_name: str, distance_m: float) -> None:
    """«<about_name> está cerca (~X m)» to this phone."""
