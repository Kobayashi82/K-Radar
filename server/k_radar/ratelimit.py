"""Failed-attempt limiter, in memory (one process). Keys are e.g. "ip:1.2.3.4" or "user:7"."""

import threading
import time
from collections import defaultdict, deque

from . import config


class FailureLimiter:
    def __init__(self, max_failures: int | None = None, window_s: int | None = None):
        self.max_failures = max_failures or config.RATE_MAX_FAILURES
        self.window_s = window_s or config.RATE_WINDOW_S
        self._hits: dict[str, deque[float]] = defaultdict(deque)
        self._lock = threading.Lock()

    def _trim(self, q: deque[float], now: float) -> None:
        while q and q[0] <= now - self.window_s:
            q.popleft()

    def blocked(self, *keys: str) -> bool:
        now = time.monotonic()
        with self._lock:
            for key in keys:
                q = self._hits.get(key)
                if q is None:
                    continue
                self._trim(q, now)
                if len(q) >= self.max_failures:
                    return True
                if not q:
                    del self._hits[key]
        return False

    def fail(self, *keys: str) -> None:
        now = time.monotonic()
        with self._lock:
            for key in keys:
                q = self._hits[key]
                self._trim(q, now)
                q.append(now)

    def reset(self) -> None:
        with self._lock:
            self._hits.clear()
