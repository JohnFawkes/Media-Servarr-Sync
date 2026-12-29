"""
Media Servarr Sync
------------------
Webhook receiver for Sonarr & Radarr that triggers targeted Plex folder scans.

Logic:
1. Webhooks are immediately placed in a deduplicated Queue.
2. A background worker processes the queue after a configurable delay.
3. (Optional) Rclone VFS cache is cleared/refreshed for the specific path
   when USE_RCLONE=true. Skip entirely if you don't use rclone.
4. Plex is triggered to perform a partial scan with retries on timeout.
5. Health endpoint exposes queue depth, worker status, and recent history.
"""

import os
import time
import json
import re
import threading
import requests
import urllib.parse
import queue
import logging
import signal
import sys
import sqlite3
import ipaddress
import math
import secrets as _secrets
import hashlib
import base64
from dataclasses import dataclass, field
from datetime import datetime, timezone
from functools import wraps
from typing import Optional
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

import plexapi
from waitress import serve

try:
    import apprise
except ImportError:                       # pragma: no cover - optional dependency
    apprise = None

# iPhone push (APNs) needs HTTP/2, which requests can't speak, and ES256
# signing. Both optional: without them push is simply unavailable.
try:
    import httpx
    from cryptography.hazmat.primitives import hashes as _crypto_hashes
    from cryptography.hazmat.primitives import serialization as _crypto_serialization
    from cryptography.hazmat.primitives.asymmetric import ec as _crypto_ec
    from cryptography.hazmat.primitives.asymmetric.utils import decode_dss_signature as _decode_dss_signature
except ImportError:                       # pragma: no cover - optional dependency
    httpx = None

from flask import Flask, request, jsonify, render_template, session, redirect, url_for, make_response, send_file, \
    has_request_context, Blueprint, g as flask_g
from flask.sessions import SecureCookieSessionInterface
from flask_wtf.csrf import CSRFProtect
from werkzeug.security import generate_password_hash, check_password_hash
from dotenv import load_dotenv
from plexapi.server import PlexServer
from plexapi.myplex import MyPlexAccount
from plexapi.base import MediaContainer

# ---------------------------------------------------------------------------
# Timezone — resolved before logging so timestamps are correct from line 1
# ---------------------------------------------------------------------------
load_dotenv()

def _resolve_tz() -> timezone:
    tz_name = os.getenv("TZ", "").strip()
    if tz_name:
        try:
            return ZoneInfo(tz_name)
        except ZoneInfoNotFoundError:
            print(f"WARNING: Unknown timezone '{tz_name}', falling back to UTC", flush=True)
    return timezone.utc

LOCAL_TZ = _resolve_tz()


def now_local() -> datetime:
    """Return the current time in the configured timezone."""
    return datetime.now(LOCAL_TZ)


# ---------------------------------------------------------------------------
# Logging — timezone-aware timestamps
# ---------------------------------------------------------------------------

class _TZFormatter(logging.Formatter):
    """Logging formatter that stamps records in LOCAL_TZ."""
    def formatTime(self, record, datefmt=None):
        dt = datetime.fromtimestamp(record.created, tz=LOCAL_TZ)
        return dt.strftime(datefmt or "%Y-%m-%dT%H:%M:%S%z")


_handler = logging.StreamHandler(sys.stdout)
_handler.setFormatter(_TZFormatter(
    fmt="%(asctime)s [%(levelname)s] %(message)s",
    datefmt="%Y-%m-%dT%H:%M:%S%z",
))
logging.basicConfig(level=logging.INFO, handlers=[_handler])
log = logging.getLogger(__name__)

# Apprise is silenced because we report every outcome ourselves, and its own
# output is misleading here: probing whether it can handle a target logs
# "Unparseable URL" at ERROR for every plain webhook, which is an expected
# case that falls through to the built-in HTTP sender.
logging.getLogger('apprise').setLevel(logging.CRITICAL)
# httpx (iPhone push) logs every request URL at INFO, and an APNs URL ends in
# the phone's device token. ApnsSender logs the outcomes that matter.
logging.getLogger('httpx').setLevel(logging.WARNING)
logging.getLogger('httpcore').setLevel(logging.WARNING)

app = Flask(__name__)
csrf = CSRFProtect(app)


def request_is_https() -> bool:
    """True when the browser reached us over HTTPS — directly, or through a
    reverse proxy that says so in X-Forwarded-Proto.

    The header is client-controllable when nothing sits in front of the app,
    but the only thing it decides is the Secure flag on that same client's
    own cookie, so a spoofed value can hurt nobody but the sender.
    """
    if request.is_secure:
        return True
    forwarded = request.headers.get("X-Forwarded-Proto", "")
    # Proxies append; the leftmost entry is the hop the browser itself used.
    return forwarded.split(",")[0].strip().lower() == "https"


class _SessionInterface(SecureCookieSessionInterface):
    """Decide the session cookie's Secure attribute per request.

    Flask's own SESSION_COOKIE_SECURE is a fixed boolean, which forces a choice
    between leaving the cookie readable over plain HTTP and breaking LAN access
    over http:// altogether. "auto" (the default) marks it Secure exactly when
    the page was served over HTTPS, so both keep working.
    """

    def get_cookie_secure(self, app):
        if SESSION_COOKIE_SECURE == "always":
            return True
        if SESSION_COOKIE_SECURE == "off":
            return False
        return has_request_context() and request_is_https()


app.session_interface = _SessionInterface()


@app.after_request
def _no_store_by_default(resp):
    """Keep authenticated pages out of every cache.

    Flask sends no Cache-Control at all, so a reverse proxy with caching
    turned on (nginx proxy_cache, Cloudflare "Cache Everything") will store a
    rendered, logged-in page and replay it — back to the same user after they
    log out, and to anonymous visitors who never signed in. Browsers can
    reuse it for history navigations too.

    Handlers that genuinely want their response cached — the artwork proxy,
    the map-tile proxy, static files — set their own Cache-Control, and are
    left exactly as they are.
    """
    if 'Cache-Control' not in resp.headers:
        resp.headers['Cache-Control'] = 'no-store, no-cache, must-revalidate, private, max-age=0'
        resp.headers['Pragma'] = 'no-cache'
        resp.headers['Expires'] = '0'
    return resp


@app.template_filter('datetimeformat')
def _datetimeformat(ts):
    """Format a Unix timestamp as a local date/time string."""
    try:
        return datetime.fromtimestamp(int(ts), tz=LOCAL_TZ).strftime('%Y-%m-%d %H:%M')
    except Exception:
        return str(ts) if ts else ''

# ---------------------------------------------------------------------------
# Helpers
# ---------------------------------------------------------------------------

def parse_duration(duration_str) -> int:
    """Convert a duration string like '30s', '5m', '1h' to seconds."""
    if not duration_str:
        return 0
    s = str(duration_str).strip().lower()
    if s.isdigit():
        return int(s)
    match = re.match(r'^(\d+)([smhd])$', s)
    if not match:
        return 0
    value, unit = match.groups()
    multipliers = {'s': 1, 'm': 60, 'h': 3600, 'd': 86400}
    return int(value) * multipliers[unit]


def normalize_path(path: str, is_dir: bool = True) -> str:
    if not path or not isinstance(path, str):
        return ""
    clean = path.strip().replace('\\', '/').rstrip('/')
    return clean + '/' if is_dir else clean


def path_has_prefix(path: str, prefix: str) -> bool:
    """True when `prefix` matches `path` on a path-segment boundary.

    A plain str.startswith() would treat '/mnt/media/tv' as a prefix of
    '/mnt/media/tv4k/Show', mapping the path (or picking the Plex section)
    of a completely unrelated library. Only an exact match or a match
    followed by '/' counts.
    """
    if not path or not prefix:
        return False
    p = prefix.rstrip('/')
    if not p:                       # prefix was '/' — matches any absolute path
        return path.startswith('/')
    return path == p or path.startswith(p + '/')


def apply_path_mapping(path: str, mapping: dict, label: str, is_dir: bool = True) -> str:
    orig = normalize_path(path, is_dir=False)
    lower = orig.lower()
    for prefix in sorted(mapping.keys(), key=len, reverse=True):
        if path_has_prefix(lower, prefix):
            result = normalize_path(str(mapping[prefix]) + orig[len(prefix.rstrip('/')):], is_dir=is_dir)
            log.debug("[%s] Map: '%s' -> '%s'", label, orig, result)
            return result
    return normalize_path(orig, is_dir=is_dir)


def safe_int(value, default: int, minimum: Optional[int] = None,
             maximum: Optional[int] = None) -> int:
    """Best-effort int conversion that never raises.

    Used for anything user-supplied (query strings, form fields, values typed
    into the Settings page) so a stray non-numeric value returns the default
    instead of surfacing as an HTTP 500 — or, for config read at import time,
    preventing the process from starting at all.
    """
    try:
        out = int(str(value).strip())
    except (TypeError, ValueError, AttributeError):
        return default
    if minimum is not None and out < minimum:
        return minimum
    if maximum is not None and out > maximum:
        return maximum
    return out


# ---------------------------------------------------------------------------
# Settings store — DB-backed overrides for values not set via environment.
# An env var always wins; anything left unset can be configured from the
# Settings page instead and is persisted here.
# ---------------------------------------------------------------------------

class SettingsStore:
    """Thread-safe SQLite-backed key/value settings store."""
    def __init__(self, db_path: str = "/data/settings.db"):
        self._db_path = db_path
        self._lock = threading.Lock()
        os.makedirs(os.path.dirname(db_path), exist_ok=True)
        with sqlite3.connect(self._db_path) as conn:
            conn.execute("CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            conn.commit()

    def get(self, key: str, default: str = "") -> str:
        with self._lock, sqlite3.connect(self._db_path) as conn:
            row = conn.execute("SELECT value FROM settings WHERE key = ?", (key,)).fetchone()
            return row[0] if row is not None else default

    def set(self, key: str, value: str):
        with self._lock, sqlite3.connect(self._db_path) as conn:
            conn.execute("""
                INSERT INTO settings (key, value) VALUES (?, ?)
                ON CONFLICT(key) DO UPDATE SET value = excluded.value
            """, (key, value))
            conn.commit()

    def all(self) -> dict:
        with self._lock, sqlite3.connect(self._db_path) as conn:
            return dict(conn.execute("SELECT key, value FROM settings").fetchall())


settings_store = SettingsStore()
_RANDOM_SECRET_KEY = os.urandom(24).hex()  # stable fallback for this process's lifetime


def _cfg_raw(key: str, default: str = "") -> str:
    """Resolve a config value: environment variable wins, then the settings
    DB, then the given default."""
    env_val = os.environ.get(key)
    if env_val is not None and env_val != "":
        return env_val
    stored = settings_store.get(key)
    if stored:
        return stored
    return default


def _cfg_is_env(key: str) -> bool:
    """True if this key is pinned by an environment variable (locked in the UI)."""
    val = os.environ.get(key)
    return val is not None and val != ""


def parse_json_env(key: str) -> dict:
    raw = _cfg_raw(key, "{}").strip().strip("'")
    try:
        data = json.loads(raw)
        return {normalize_path(k, is_dir=False).lower(): v for k, v in data.items()}
    except Exception as exc:
        log.error("Failed to parse %s: %s", key, exc)
        return {}


# ---------------------------------------------------------------------------
# Configuration
# ---------------------------------------------------------------------------

# PORT and DEMO_MODE are process/deploy-level — bound at startup, not
# editable from the Settings page (would need a restart to take effect).
PORT      = int(os.getenv("PORT", "5000"))
DEMO_MODE = os.getenv("DEMO_MODE", "false").strip().lower() in ("1", "true", "yes")

# Accepted NOTIFY_ON values — defined here because load_config() runs at import,
# before the notification helpers further down are reached.
NOTIFY_ON_CHOICES = ("error", "all", "off")

# When a configured mention is attached. Pinging somebody for every successful
# sync gets old fast, so failures-only is the default.
NOTIFY_MENTION_ON_CHOICES = ("error", "all")

# How notifiarr:// targets are sent: through Apprise, or straight to
# Notifiarr's API by send_via_notifiarr(). Apprise fixes the 👉 in front of a
# mention and repeats the mention inside the embed; direct delivery doesn't.
NOTIFIARR_DELIVERY_CHOICES = ("apprise", "direct")

# Auto retry bounds. A retry within seconds of a failure usually fails the same
# way, and a cap stops a broken folder being rescanned all day.
AUTO_RETRY_MIN_DELAY = 60
AUTO_RETRY_MAX_ATTEMPTS = 10
# A failure is retried automatically only within this long after its retry was
# due, so switching the feature on doesn't rescan last week's failures and a
# long outage doesn't release a flood of retries.
AUTO_RETRY_WINDOW = 86400

# The iOS app's bundle id, which APNs calls the topic.
APNS_DEFAULT_TOPIC = "io.github.johnfawkes.mediaservarrsync"

# When the session cookie carries the Secure attribute. See _SessionInterface.
SESSION_COOKIE_SECURE_CHOICES = ("auto", "always", "off")
_SESSION_COOKIE_SECURE_ALIASES = {"true": "always", "1": "always", "yes": "always", "on": "always",
                                  "false": "off", "0": "off", "no": "off"}


# Werkzeug's own formats, e.g. "scrypt:32768:8:1$<salt>$<hex>". Matched strictly
# so a plaintext password can't be mistaken for a hash.
_PASSWORD_HASH_RE = re.compile(r'^(?:scrypt:\d+:\d+:\d+|pbkdf2:sha\d+:\d+)\$[^$]+\$[0-9a-f]+$')


def is_password_hash(value) -> bool:
    return bool(value) and bool(_PASSWORD_HASH_RE.match(value))


def hash_admin_password(plain: str) -> str:
    """Salted hash of the admin password, checked before it's handed back —
    a stored hash that doesn't verify would lock the admin out."""
    hashed = generate_password_hash(plain)
    if not check_password_hash(hashed, plain):
        raise RuntimeError("generated password hash did not verify")
    return hashed


def text_equal(a: str, b: str) -> bool:
    """Constant-time string comparison that also accepts non-ASCII.

    secrets.compare_digest raises TypeError on a str containing any non-ASCII
    character, which turned logging in as 'josé' or with 'pässword' into an
    HTTP 500. Comparing the UTF-8 bytes has no such limit."""
    return _secrets.compare_digest(a.encode("utf-8"), b.encode("utf-8"))


def check_admin_password(candidate: str) -> bool:
    """Verify a login attempt against MANUAL_PASS.

    The stored value is normally a salted hash. A plaintext value is still
    honoured, because MANUAL_PASS set in the environment is the operator's own
    file and is never rewritten — and that path is also the way back in after
    rolling back to a version that predates hashing."""
    stored = MANUAL_PASS
    if is_password_hash(stored):
        try:
            return check_password_hash(stored, candidate)
        except Exception as exc:          # corrupt hash: refuse, never crash login
            log.error("Stored admin password hash could not be checked: %s", exc)
            return False
    return text_equal(candidate, stored)


def load_config():
    """(Re)load all env/DB-backed configuration into module globals. Called
    once at startup and again after a Settings page save so changes take
    effect immediately without a process restart."""
    global PLEX_URL, PLEX_TOKEN, PLEX_TIMEOUT, WEBHOOK_DELAY, MINIMUM_AGE, \
        HISTORY_DAYS, SYNC_COOLDOWN, MANUAL_USER, MANUAL_PASS, SECRET_KEY, \
        SONARR_URL, SONARR_API_KEY, RADARR_URL, RADARR_API_KEY, \
        ONBOARD_WIKI_URL, ONBOARD_REQUEST_URL, USE_RCLONE, RCLONE_RC_URL, \
        RCLONE_RC_USER, RCLONE_RC_PASS, RCLONE_MOUNT_ROOT, PLEX_IDENTIFIER, \
        PATH_REPLACEMENTS, RCLONE_PATH_REPLACEMENTS, SECTION_MAPPING, \
        NOTIFY_URLS, NOTIFY_ON, NOTIFY_MENTION, NOTIFY_MENTION_ON, SESSION_COOKIE_SECURE, \
        NOTIFIARR_DELIVERY, NOTIFIARR_MENTION_EMOJI, PUBLIC_URL, \
        AUTO_RETRY, AUTO_RETRY_DELAY, AUTO_RETRY_ATTEMPTS, \
        APNS_KEY_ID, APNS_TEAM_ID, APNS_AUTH_KEY, APNS_TOPIC

    PLEX_URL        = _cfg_raw("PLEX_URL", "http://127.0.0.1:32400").rstrip('/')
    PLEX_TOKEN      = _cfg_raw("PLEX_TOKEN", "")
    PLEX_TIMEOUT    = parse_duration(_cfg_raw("PLEX_TIMEOUT", "60")) or 60
    WEBHOOK_DELAY   = parse_duration(_cfg_raw("WEBHOOK_DELAY", "30"))
    MINIMUM_AGE     = parse_duration(_cfg_raw("MINIMUM_AGE", "0"))
    HISTORY_DAYS    = safe_int(_cfg_raw("HISTORY_DAYS", "7"), 7, minimum=1)
    SYNC_COOLDOWN   = parse_duration(_cfg_raw("SYNC_COOLDOWN", "5m"))
    # Retry a failed sync on its own, AUTO_RETRY_DELAY after it failed, up to
    # AUTO_RETRY_ATTEMPTS times per failure. Off unless switched on.
    AUTO_RETRY          = _cfg_raw("AUTO_RETRY", "false").strip().lower() in ("1", "true", "yes")
    AUTO_RETRY_DELAY    = max(parse_duration(_cfg_raw("AUTO_RETRY_DELAY", "15m")) or 900, AUTO_RETRY_MIN_DELAY)
    AUTO_RETRY_ATTEMPTS = safe_int(_cfg_raw("AUTO_RETRY_ATTEMPTS", "3"), 3, minimum=1)
    AUTO_RETRY_ATTEMPTS = min(AUTO_RETRY_ATTEMPTS, AUTO_RETRY_MAX_ATTEMPTS)
    MANUAL_USER     = _cfg_raw("MANUAL_USER", "admin")
    # settings.db used to keep the admin password in plaintext. Hash it in
    # place the first time it's seen. A password set in the environment is
    # the operator's own file and is left exactly as it is.
    stored_pass = settings_store.get("MANUAL_PASS")
    if stored_pass and not is_password_hash(stored_pass):
        try:
            settings_store.set("MANUAL_PASS", hash_admin_password(stored_pass))
            log.info("Admin password in settings.db converted to a salted hash")
        except Exception as exc:
            log.error("Could not hash the stored admin password, leaving it as is: %s", exc)
    MANUAL_PASS     = _cfg_raw("MANUAL_PASS", "password")
    # Used to sign session cookies — set a long random string in your .env or Settings
    SECRET_KEY      = _cfg_raw("SECRET_KEY", "") or _RANDOM_SECRET_KEY

    # Optional Sonarr/Radarr API credentials — used to look up quality profile names.
    # If unset, quality_profile badges are simply omitted.
    SONARR_URL     = _cfg_raw("SONARR_URL", "").rstrip('/')
    SONARR_API_KEY = _cfg_raw("SONARR_API_KEY", "")
    RADARR_URL     = _cfg_raw("RADARR_URL", "").rstrip('/')
    RADARR_API_KEY = _cfg_raw("RADARR_API_KEY", "")

    # Onboarding / offboarding links shown on the invite page
    ONBOARD_WIKI_URL    = _cfg_raw("ONBOARD_WIKI_URL", "").rstrip('/')
    ONBOARD_REQUEST_URL = _cfg_raw("ONBOARD_REQUEST_URL", "").rstrip('/')
    # Where people outside the network reach this server. Invite links use it
    # when set, so a link copied from the app or a LAN address still works.
    PUBLIC_URL          = _cfg_raw("PUBLIC_URL", "").rstrip('/')

    # Notifications — one or more targets notified when a sync finishes.
    # Anything Apprise understands (discord://, tgram://, mailto://, …) plus
    # plain http(s) webhooks. NOTIFY_ON: 'error' (default), 'all', or 'off'.
    # NOTIFY_URL is the original single-target name, kept as an alias.
    NOTIFY_URLS = _cfg_raw("NOTIFY_URLS", "").strip() or _cfg_raw("NOTIFY_URL", "").strip()
    NOTIFY_ON   = _cfg_raw("NOTIFY_ON", "error").strip().lower()
    if NOTIFY_ON not in NOTIFY_ON_CHOICES:
        log.warning("Unknown NOTIFY_ON value %r — falling back to 'error'", NOTIFY_ON)
        NOTIFY_ON = "error"

    # Who to tag in the notification, e.g. "@everyone" or "user:123456789".
    NOTIFY_MENTION    = _cfg_raw("NOTIFY_MENTION", "").strip()
    NOTIFY_MENTION_ON = _cfg_raw("NOTIFY_MENTION_ON", "error").strip().lower()
    if NOTIFY_MENTION_ON not in NOTIFY_MENTION_ON_CHOICES:
        log.warning("Unknown NOTIFY_MENTION_ON value %r — falling back to 'error'",
                    NOTIFY_MENTION_ON)
        NOTIFY_MENTION_ON = "error"

    # Notifiarr: 'apprise' (default) or 'direct'. The emoji goes in front of
    # the mention, and only direct delivery can use it — Apprise fixes its own.
    NOTIFIARR_DELIVERY = _cfg_raw("NOTIFIARR_DELIVERY", "apprise").strip().lower()
    if NOTIFIARR_DELIVERY not in NOTIFIARR_DELIVERY_CHOICES:
        log.warning("Unknown NOTIFIARR_DELIVERY value %r — falling back to 'apprise'",
                    NOTIFIARR_DELIVERY)
        NOTIFIARR_DELIVERY = "apprise"
    NOTIFIARR_MENTION_EMOJI = _cfg_raw("NOTIFIARR_MENTION_EMOJI", "").strip()

    # iPhone push notifications through Apple's APNs, with the key from the
    # Apple Developer account that signs the iOS app. APNS_AUTH_KEY is the
    # .p8 file's contents (newlines optional) or a path to the file.
    APNS_KEY_ID   = _cfg_raw("APNS_KEY_ID", "").strip()
    APNS_TEAM_ID  = _cfg_raw("APNS_TEAM_ID", "").strip()
    APNS_AUTH_KEY = _cfg_raw("APNS_AUTH_KEY", "").strip()
    APNS_TOPIC    = _cfg_raw("APNS_TOPIC", "").strip() or APNS_DEFAULT_TOPIC

    # Rclone — set USE_RCLONE=false to skip all rclone calls entirely
    USE_RCLONE        = _cfg_raw("USE_RCLONE", "false").strip().lower() in ("1", "true", "yes")
    RCLONE_RC_URL     = _cfg_raw("RCLONE_RC_URL", "").rstrip('/')
    RCLONE_RC_USER    = _cfg_raw("RCLONE_RC_USER", "")
    RCLONE_RC_PASS    = _cfg_raw("RCLONE_RC_PASS", "")
    RCLONE_MOUNT_ROOT = _cfg_raw("RCLONE_MOUNT_ROOT", "").rstrip('/')

    plexapi.TIMEOUT = PLEX_TIMEOUT

    # PlexAPI reads PLEXAPI_HEADER_IDENTIFIER from the environment automatically on import.
    # We set it explicitly here as well so it's always applied regardless of import order.
    PLEX_IDENTIFIER           = _cfg_raw("PLEXAPI_HEADER_IDENTIFIER", "media-servarr-sync")
    plexapi.X_PLEX_IDENTIFIER = PLEX_IDENTIFIER
    plexapi.X_PLEX_PRODUCT    = PLEX_IDENTIFIER

    PATH_REPLACEMENTS        = parse_json_env("PATH_REPLACEMENTS")
    RCLONE_PATH_REPLACEMENTS = parse_json_env("RCLONE_PATH_REPLACEMENTS")
    SECTION_MAPPING          = parse_json_env("SECTION_MAPPING")

    # Apply secret key now that config is loaded
    app.secret_key = SECRET_KEY

    # Plain true/false are accepted too, for anyone who knows Flask's own
    # boolean setting of the same name.
    raw_secure = _cfg_raw("SESSION_COOKIE_SECURE", "auto").strip().lower()
    SESSION_COOKIE_SECURE = _SESSION_COOKIE_SECURE_ALIASES.get(raw_secure, raw_secure)
    if SESSION_COOKIE_SECURE not in SESSION_COOKIE_SECURE_CHOICES:
        log.warning("Unknown SESSION_COOKIE_SECURE value %r — falling back to 'auto'", raw_secure)
        SESSION_COOKIE_SECURE = "auto"

    # `history` is constructed after the first load_config() call, so it only
    # exists on subsequent (Settings-page) reloads — keep its retention window
    # in step with HISTORY_DAYS so the change takes effect without a restart.
    _history = globals().get('history')
    if _history is not None:
        _history.set_retention(HISTORY_DAYS)


load_config()


# ---------------------------------------------------------------------------
# Quality profile lookup (Sonarr / Radarr API)
# ---------------------------------------------------------------------------

# Two-level cache: profile list (id→name) and per-series/movie id→profile_id.
# Both are loaded lazily on the first webhook and held in memory.
_qp_profiles:    dict[str, dict[int, str]] = {}   # arr_type → {profile_id: name}
_qp_series_map:  dict[str, dict[int, int]] = {}   # arr_type → {item_id: profile_id}
_qp_lock = threading.Lock()

_cf_cache: dict[str, list] = {}   # arr_type → [{id, name, ...}, ...]
_cf_lock  = threading.Lock()

# ---------------------------------------------------------------------------
# Geo-IP cache (server-side proxy to ipinfo.io)
# ---------------------------------------------------------------------------
_geo_cache: dict[str, dict] = {}   # ip → {status, city, country, lat, lon, ...}
_geo_cache_lock = threading.Lock()
_GEO_CACHE_MAX = 512               # bound the cache; entries expire after 24 h anyway


def _geo_cache_put(ip: str, data: dict) -> None:
    """Store a geo lookup, evicting the oldest entries past _GEO_CACHE_MAX.

    Must be called with _geo_cache_lock held.
    """
    _geo_cache[ip] = data
    if len(_geo_cache) > _GEO_CACHE_MAX:
        for stale in sorted(_geo_cache, key=lambda k: _geo_cache[k].get('_ts', 0))[:len(_geo_cache) - _GEO_CACHE_MAX]:
            _geo_cache.pop(stale, None)



def _sanitize_floats(obj):
    """Recursively replace NaN/Infinity float values with None (valid JSON)."""
    if isinstance(obj, dict):
        return {k: _sanitize_floats(v) for k, v in obj.items()}
    if isinstance(obj, list):
        return [_sanitize_floats(v) for v in obj]
    if isinstance(obj, float) and (math.isnan(obj) or math.isinf(obj)):
        return None
    return obj


def _get_quality_profile_name(arr_type: str, item_id: int) -> str:
    """Return the quality-profile name for a Sonarr series or Radarr movie.

    Returns "" if credentials are not configured or the API call fails.
    """
    url = SONARR_URL if arr_type == "sonarr" else RADARR_URL
    key = SONARR_API_KEY if arr_type == "sonarr" else RADARR_API_KEY
    if not url or not key:
        log.debug("[%s] Quality profile lookup skipped — %s_URL / %s_API_KEY not set",
                  arr_type.upper(), arr_type.upper(), arr_type.upper())
        return ""
    if not item_id:
        return ""

    headers = {"X-Api-Key": key}
    label   = arr_type.upper()

    with _qp_lock:
        # Ensure profile list is loaded
        if arr_type not in _qp_profiles:
            try:
                r = requests.get(f"{url}/api/v3/qualityprofile",
                                 headers=headers, timeout=5)
                r.raise_for_status()
                _qp_profiles[arr_type] = {p['id']: p['name'] for p in r.json()}
                log.info("[%s] Loaded %d quality profiles from API", label,
                         len(_qp_profiles[arr_type]))
            except Exception as exc:
                log.warning("[%s] Could not load quality profiles: %s", label, exc)
                _qp_profiles[arr_type] = {}

        if arr_type not in _qp_series_map:
            _qp_series_map[arr_type] = {}

        # Look up this item's profile_id if not yet cached
        if item_id not in _qp_series_map[arr_type]:
            endpoint = "series" if arr_type == "sonarr" else "movie"
            try:
                r = requests.get(f"{url}/api/v3/{endpoint}/{item_id}",
                                 headers=headers, timeout=5)
                r.raise_for_status()
                _qp_series_map[arr_type][item_id] = r.json().get('qualityProfileId', 0)
            except Exception as exc:
                log.warning("[%s] Could not fetch %s/%d for quality profile: %s",
                            label, endpoint, item_id, exc)
                return ""

        profile_id = _qp_series_map[arr_type].get(item_id, 0)
        return _qp_profiles[arr_type].get(profile_id, "") if profile_id else ""


def _refresh_custom_formats(arr_type: str) -> None:
    """Fetch and cache all custom formats defined in Sonarr/Radarr.

    Called on startup and every hour by the scheduler thread so the cache
    stays current as users add/remove custom formats in their arr instances.
    """
    url = SONARR_URL if arr_type == "sonarr" else RADARR_URL
    key = SONARR_API_KEY if arr_type == "sonarr" else RADARR_API_KEY
    if not url or not key:
        return
    try:
        r = requests.get(f"{url}/api/v3/customformat",
                         headers={"X-Api-Key": key}, timeout=10)
        r.raise_for_status()
        formats = r.json()
        with _cf_lock:
            _cf_cache[arr_type] = formats
        log.info("[%s] Custom format cache refreshed — %d formats",
                 arr_type.upper(), len(formats))
    except Exception as exc:
        log.warning("[%s] Could not refresh custom formats: %s", arr_type.upper(), exc)


def _fetch_custom_formats_for_file(arr_type: str, file_id: int) -> list[str]:
    """Return matched custom-format names for a specific episode/movie file.

    Calls /api/v3/episodefile/{id} (Sonarr) or /api/v3/moviefile/{id} (Radarr)
    which includes the resolved customFormats for that file — information not
    reliably present in the webhook payload.

    Returns [] if credentials are not configured or the API call fails.
    """
    if not file_id:
        return []
    url = SONARR_URL if arr_type == "sonarr" else RADARR_URL
    key = SONARR_API_KEY if arr_type == "sonarr" else RADARR_API_KEY
    if not url or not key:
        return []
    endpoint = "episodefile" if arr_type == "sonarr" else "moviefile"
    try:
        r = requests.get(f"{url}/api/v3/{endpoint}/{file_id}",
                         headers={"X-Api-Key": key}, timeout=5)
        r.raise_for_status()
        names = [cf['name'] for cf in r.json().get('customFormats', []) if cf.get('name')]
        log.info("[%s] API custom formats for %s/%d: %r",
                 arr_type.upper(), endpoint, file_id, names)
        return names
    except Exception as exc:
        log.warning("[%s] Could not fetch custom formats for %s/%d: %s",
                    arr_type.upper(), endpoint, file_id, exc)
        return []


# ---------------------------------------------------------------------------
# State
# ---------------------------------------------------------------------------

@dataclass
class SyncTask:
    section_id: str
    raw_path: str
    rclone_host_path: str
    age_check_path: str
    mapped_folder: str
    label: str
    episode: str = ""
    quality: str = ""
    custom_formats: str = ""   # JSON-encoded list of format name strings
    quality_profile: str = ""  # e.g. "HD-1080p" from Sonarr/Radarr quality profiles
    retry_of: int = 0          # history id of the failed sync this retries, else 0
    auto_retry: bool = False   # queued by the auto-retry scheduler rather than a click
    queued_at: float = field(default_factory=time.monotonic)

    def __eq__(self, other):
        return isinstance(other, SyncTask) and self.mapped_folder == other.mapped_folder

    def __hash__(self):
        return hash(self.mapped_folder)


class SyncHistory:
    """Thread-safe SQLite-backed sync history with configurable retention."""
    def __init__(self, db_path: str = "/data/sync_history.db", retention_days: int = 7):
        self._db_path = db_path
        self._retention_days = retention_days
        self._lock = threading.Lock()
        self._init_db()

    def _init_db(self):
        """Initialize database schema."""
        os.makedirs(os.path.dirname(self._db_path), exist_ok=True)
        with sqlite3.connect(self._db_path) as conn:
            conn.execute("""
                CREATE TABLE IF NOT EXISTS sync_history (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    ts TEXT NOT NULL,
                    label TEXT NOT NULL,
                    path TEXT NOT NULL,
                    status TEXT NOT NULL,
                    error TEXT,
                    duration_s REAL NOT NULL,
                    created_at INTEGER NOT NULL,
                    episode TEXT
                )
            """)
            conn.execute("CREATE INDEX IF NOT EXISTS idx_created_at ON sync_history(created_at DESC)")
            # Migrate existing databases that lack newer columns
            existing = {row[1] for row in conn.execute("PRAGMA table_info(sync_history)")}
            if 'episode' not in existing:
                conn.execute("ALTER TABLE sync_history ADD COLUMN episode TEXT")
            if 'quality' not in existing:
                conn.execute("ALTER TABLE sync_history ADD COLUMN quality TEXT DEFAULT ''")
            if 'custom_formats' not in existing:
                conn.execute("ALTER TABLE sync_history ADD COLUMN custom_formats TEXT DEFAULT ''")
            if 'quality_profile' not in existing:
                conn.execute("ALTER TABLE sync_history ADD COLUMN quality_profile TEXT DEFAULT ''")
            # The path as Sonarr/Radarr sent it, before PATH_REPLACEMENTS. A
            # retry needs it: `path` is already mapped, and mapping it a second
            # time can rewrite it again (e.g. /data -> /data/media).
            if 'raw_path' not in existing:
                conn.execute("ALTER TABLE sync_history ADD COLUMN raw_path TEXT DEFAULT ''")
            if 'retry_of' not in existing:
                conn.execute("ALTER TABLE sync_history ADD COLUMN retry_of INTEGER DEFAULT 0")
            # 1 for a retry the auto-retry scheduler queued; counts its attempts.
            if 'auto_retry' not in existing:
                conn.execute("ALTER TABLE sync_history ADD COLUMN auto_retry INTEGER DEFAULT 0")
            conn.execute("CREATE INDEX IF NOT EXISTS idx_retry_of ON sync_history(retry_of)")
            conn.commit()

    def set_retention(self, retention_days: int):
        """Update the retention window (called after a Settings-page save)."""
        with self._lock:
            self._retention_days = retention_days

    def add(self, entry: dict) -> int:
        """Add a sync entry and prune old records. Returns the new entry's id."""
        with self._lock:
            cutoff = time.time() - (self._retention_days * 86400)
            with sqlite3.connect(self._db_path) as conn:
                cur = conn.execute("""
                    INSERT INTO sync_history
                        (ts, label, path, status, error, duration_s, created_at, episode, quality,
                         custom_formats, quality_profile, raw_path, retry_of, auto_retry)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, (
                    entry['ts'],
                    entry['label'],
                    entry['path'],
                    entry['status'],
                    entry.get('error', ''),
                    entry['duration_s'],
                    time.time(),
                    entry.get('episode', ''),
                    entry.get('quality', ''),
                    entry.get('custom_formats', ''),
                    entry.get('quality_profile', ''),
                    entry.get('raw_path', ''),
                    entry.get('retry_of', 0) or 0,
                    1 if entry.get('auto_retry') else 0,
                ))
                # Prune old entries
                conn.execute("DELETE FROM sync_history WHERE created_at < ?", (cutoff,))
                conn.commit()
                return cur.lastrowid

    def get_recent(self, limit: int = 50, offset: int = 0,
                   search: str = "", status_filter: str = "",
                   quality_filter: str = "", profile_filter: str = "", after_id: int = 0) -> list:
        """Get recent entries with optional path search and status filter.

        after_id: only rows newer than this id — the companion app uses it to
        find failures it hasn't notified about yet."""
        with self._lock:
            with sqlite3.connect(self._db_path) as conn:
                conn.row_factory = sqlite3.Row
                conditions, params = [], []
                if search:
                    conditions.append("path LIKE ?")
                    params.append(f"%{search}%")
                if status_filter:
                    conditions.append("status = ?")
                    params.append(status_filter)
                if quality_filter:
                    conditions.append("quality = ?")
                    params.append(quality_filter)
                if profile_filter:
                    conditions.append("quality_profile = ?")
                    params.append(profile_filter)
                if after_id:
                    conditions.append("id > ?")
                    params.append(after_id)
                # retry_status: outcome of the latest retry made after this row,
                # or None. Retries point at the chain's original failure, so it
                # shows the final result; the direct-link match covers rows from
                # v0.29.0, which pointed at whichever entry was clicked.
                query = (
                    "SELECT id, ts, label, path, status, error, duration_s, episode, quality,"
                    " custom_formats, quality_profile, raw_path, retry_of, auto_retry,"
                    " (SELECT r.status FROM sync_history r"
                    "  WHERE (r.retry_of = sync_history.id"
                    "         OR (sync_history.retry_of > 0 AND r.retry_of = sync_history.retry_of))"
                    "    AND r.id > sync_history.id ORDER BY r.id DESC LIMIT 1) AS retry_status"
                    " FROM sync_history"
                )
                if conditions:
                    query += " WHERE " + " AND ".join(conditions)
                query += " ORDER BY created_at DESC LIMIT ? OFFSET ?"
                params.extend([limit, offset])
                cursor = conn.execute(query, params)
                return [dict(row) for row in cursor.fetchall()]

    def get(self, entry_id: int):
        """One entry by id, or None."""
        with self._lock:
            with sqlite3.connect(self._db_path) as conn:
                conn.row_factory = sqlite3.Row
                row = conn.execute(
                    "SELECT id, ts, label, path, status, error, episode, quality,"
                    " custom_formats, quality_profile, raw_path, retry_of, auto_retry,"
                    " (SELECT r.status FROM sync_history r"
                    "  WHERE (r.retry_of = sync_history.id"
                    "         OR (sync_history.retry_of > 0 AND r.retry_of = sync_history.retry_of))"
                    "    AND r.id > sync_history.id ORDER BY r.id DESC LIMIT 1) AS retry_status"
                    " FROM sync_history WHERE id = ?", (entry_id,)).fetchone()
                return dict(row) if row else None

    def auto_retry_pending(self, delay_s: int, max_attempts: int, now: float = None) -> dict:
        """Failures the auto-retry scheduler will retry: {row id: (due_at, attempt)}.

        A row qualifies when it's the latest entry of its retry chain and failed,
        no later sync of the same folder succeeded, the chain has had fewer than
        `max_attempts` automatic retries, and its retry fell due within the last
        AUTO_RETRY_WINDOW. due_at is a Unix time (created_at + delay_s), so a row
        that isn't due yet is included for the history to show. attempt is the
        number this retry would be, from 1.
        """
        now = time.time() if now is None else now
        with self._lock:
            with sqlite3.connect(self._db_path) as conn:
                rows = conn.execute(
                    "SELECT h.id, h.created_at,"
                    " (SELECT COUNT(*) FROM sync_history a"
                    "   WHERE a.retry_of = COALESCE(NULLIF(h.retry_of, 0), h.id) AND a.auto_retry = 1)"
                    " FROM sync_history h"
                    " WHERE h.status = 'error' AND h.created_at >= ?"
                    "   AND NOT EXISTS (SELECT 1 FROM sync_history r WHERE r.id > h.id"
                    "       AND (r.retry_of = COALESCE(NULLIF(h.retry_of, 0), h.id) OR r.retry_of = h.id))"
                    "   AND NOT EXISTS (SELECT 1 FROM sync_history s WHERE s.id > h.id"
                    "       AND s.path = h.path AND s.status = 'ok')",
                    (now - delay_s - AUTO_RETRY_WINDOW,)).fetchall()
        return {rid: (created + delay_s, used + 1) for rid, created, used in rows if used < max_attempts}

    def count(self, search: str = "", status_filter: str = "",
              quality_filter: str = "", profile_filter: str = "", after_id: int = 0) -> int:
        """Get total number of entries matching optional search and status filter."""
        with self._lock:
            with sqlite3.connect(self._db_path) as conn:
                conditions, params = [], []
                if search:
                    conditions.append("path LIKE ?")
                    params.append(f"%{search}%")
                if status_filter:
                    conditions.append("status = ?")
                    params.append(status_filter)
                if quality_filter:
                    conditions.append("quality = ?")
                    params.append(quality_filter)
                if profile_filter:
                    conditions.append("quality_profile = ?")
                    params.append(profile_filter)
                if after_id:
                    conditions.append("id > ?")
                    params.append(after_id)
                query = "SELECT COUNT(*) FROM sync_history"
                if conditions:
                    query += " WHERE " + " AND ".join(conditions)
                cursor = conn.execute(query, params)
                return cursor.fetchone()[0]


    def get_stats(self) -> dict:
        """Return aggregate statistics for the current retention window."""
        with self._lock:
            with sqlite3.connect(self._db_path) as conn:
                row = conn.execute("""
                    SELECT
                        COUNT(*)                                              AS total,
                        SUM(CASE WHEN status = 'ok'     THEN 1 ELSE 0 END)  AS successful,
                        SUM(CASE WHEN status = 'error'  THEN 1 ELSE 0 END)  AS failed,
                        SUM(CASE WHEN label  = 'SONARR' THEN 1 ELSE 0 END)  AS sonarr,
                        SUM(CASE WHEN label  = 'RADARR' THEN 1 ELSE 0 END)  AS radarr,
                        SUM(CASE WHEN label  = 'MANUAL' THEN 1 ELSE 0 END)  AS manual,
                        ROUND(AVG(duration_s), 2)                            AS avg_duration_s
                    FROM sync_history
                """).fetchone()
                last = conn.execute("""
                    SELECT ts, status, label, path
                    FROM sync_history
                    ORDER BY created_at DESC
                    LIMIT 1
                """).fetchone()
        return {
            "total":          row[0] or 0,
            "successful":     row[1] or 0,
            "failed":         row[2] or 0,
            "sonarr":         row[3] or 0,
            "radarr":         row[4] or 0,
            "manual":         row[5] or 0,
            "avg_duration_s": row[6] or 0.0,
            "last_sync": {
                "ts":     last[0],
                "status": last[1],
                "label":  last[2],
                "path":   last[3],
            } if last else None,
        }


class InviteDB:
    """SQLite-backed invite system with per-user grant tracking and auto-expiry."""

    def __init__(self, db_path: str = "/data/invites.db"):
        self._db_path = db_path
        self._lock = threading.Lock()
        self._init_db()

    def _init_db(self):
        os.makedirs(os.path.dirname(self._db_path), exist_ok=True)
        with sqlite3.connect(self._db_path) as conn:
            conn.execute("""
                CREATE TABLE IF NOT EXISTS invites (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    token TEXT UNIQUE NOT NULL,
                    label TEXT DEFAULT '',
                    section_ids TEXT DEFAULT '[]',
                    allow_sync INTEGER DEFAULT 0,
                    allow_channels INTEGER DEFAULT 1,
                    home_user INTEGER DEFAULT 0,
                    duration_days INTEGER DEFAULT 0,
                    max_uses INTEGER DEFAULT 1,
                    uses INTEGER DEFAULT 0,
                    created_at INTEGER NOT NULL,
                    link_expires_at INTEGER,
                    status TEXT DEFAULT 'active'
                )
            """)
            conn.execute("""
                CREATE TABLE IF NOT EXISTS invite_grants (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    invite_id INTEGER NOT NULL,
                    plex_username TEXT NOT NULL,
                    accepted_at INTEGER NOT NULL,
                    access_expires_at INTEGER,
                    revoked INTEGER DEFAULT 0,
                    FOREIGN KEY (invite_id) REFERENCES invites(id)
                )
            """)
            conn.commit()

    def create(self, label: str, section_ids: list, allow_sync: bool,
               allow_channels: bool, home_user: bool, duration_days: int,
               max_uses: int, link_expires_days: int) -> str:
        token = _secrets.token_urlsafe(16)
        link_exp = int(time.time() + link_expires_days * 86400) if link_expires_days else None
        with self._lock:
            with sqlite3.connect(self._db_path) as conn:
                conn.execute("""
                    INSERT INTO invites
                        (token, label, section_ids, allow_sync, allow_channels, home_user,
                         duration_days, max_uses, created_at, link_expires_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, (token, label, json.dumps(section_ids), int(allow_sync),
                      int(allow_channels), int(home_user), duration_days,
                      max_uses, int(time.time()), link_exp))
                conn.commit()
        return token

    def get(self, token: str) -> Optional[dict]:
        with self._lock:
            with sqlite3.connect(self._db_path) as conn:
                conn.row_factory = sqlite3.Row
                row = conn.execute("SELECT * FROM invites WHERE token = ?", (token,)).fetchone()
                return dict(row) if row else None

    def list_all(self) -> list:
        with self._lock:
            with sqlite3.connect(self._db_path) as conn:
                conn.row_factory = sqlite3.Row
                rows = conn.execute(
                    "SELECT * FROM invites ORDER BY created_at DESC, id DESC"
                ).fetchall()
                return [dict(r) for r in rows]

    def record_acceptance(self, invite_id: int, plex_username: str, duration_days: int):
        access_exp = int(time.time() + duration_days * 86400) if duration_days else None
        with self._lock:
            with sqlite3.connect(self._db_path) as conn:
                conn.execute("""
                    INSERT INTO invite_grants
                        (invite_id, plex_username, accepted_at, access_expires_at)
                    VALUES (?, ?, ?, ?)
                """, (invite_id, plex_username, int(time.time()), access_exp))
                conn.execute("UPDATE invites SET uses = uses + 1 WHERE id = ?", (invite_id,))
                conn.commit()

    def get_grants(self, invite_id: Optional[int] = None) -> list:
        with self._lock:
            with sqlite3.connect(self._db_path) as conn:
                conn.row_factory = sqlite3.Row
                if invite_id is not None:
                    rows = conn.execute(
                        "SELECT * FROM invite_grants WHERE invite_id = ? ORDER BY accepted_at DESC",
                        (invite_id,)
                    ).fetchall()
                else:
                    rows = conn.execute("""
                        SELECT g.*, i.label AS invite_label, i.token AS invite_token
                        FROM invite_grants g
                        JOIN invites i ON i.id = g.invite_id
                        ORDER BY g.accepted_at DESC
                    """).fetchall()
                return [dict(r) for r in rows]

    def revoke_invite(self, token: str):
        with self._lock:
            with sqlite3.connect(self._db_path) as conn:
                conn.execute("UPDATE invites SET status = 'revoked' WHERE token = ?", (token,))
                conn.commit()

    def get_grant(self, grant_id: int) -> Optional[dict]:
        with self._lock:
            with sqlite3.connect(self._db_path) as conn:
                conn.row_factory = sqlite3.Row
                row = conn.execute(
                    "SELECT * FROM invite_grants WHERE id = ?", (grant_id,)
                ).fetchone()
                return dict(row) if row else None

    def revoke_grant(self, grant_id: int):
        with self._lock:
            with sqlite3.connect(self._db_path) as conn:
                conn.execute("UPDATE invite_grants SET revoked = 1 WHERE id = ?", (grant_id,))
                conn.commit()

    def get_expired_grants(self) -> list:
        now = int(time.time())
        with self._lock:
            with sqlite3.connect(self._db_path) as conn:
                conn.row_factory = sqlite3.Row
                rows = conn.execute("""
                    SELECT * FROM invite_grants
                    WHERE access_expires_at IS NOT NULL
                      AND access_expires_at < ?
                      AND revoked = 0
                """, (now,)).fetchall()
                return [dict(r) for r in rows]


history = SyncHistory(db_path="/data/sync_history.db", retention_days=HISTORY_DAYS)
invite_db = InviteDB(db_path="/data/invites.db")
sync_queue: queue.Queue = queue.Queue()
_in_flight: dict = {}           # mapped_folder -> SyncTask, currently queued or being processed
_cooldown: dict = {}            # mapped_folder -> expiry monotonic timestamp, recently completed
_cooldown_pending: dict = {}    # mapped_folder -> SyncTask, arrived during cooldown, deferred until it expires
_in_flight_lock = threading.Lock()


def _prune_cooldown():
    """Remove expired cooldown entries. Must be called with _in_flight_lock held."""
    now = time.monotonic()
    expired = [k for k, v in _cooldown.items() if now >= v]
    for k in expired:
        del _cooldown[k]
_worker_alive = threading.Event()
_worker_alive.set()


# ---------------------------------------------------------------------------
# Plex connection (lazy, with reconnect)
# ---------------------------------------------------------------------------

_plex: Optional[PlexServer] = None
_plex_lock = threading.Lock()


def get_plex() -> Optional[PlexServer]:
    global _plex
    with _plex_lock:
        if _plex is None:
            try:
                _plex = PlexServer(PLEX_URL, PLEX_TOKEN, timeout=PLEX_TIMEOUT)
                log.info("Connected to Plex: %s (timeout=%ds)", _plex.friendlyName, PLEX_TIMEOUT)
            except Exception as exc:
                log.error("Could not connect to Plex: %s", exc)
        return _plex


def invalidate_plex():
    """Force a reconnect on the next call."""
    global _plex
    with _plex_lock:
        _plex = None


# ---------------------------------------------------------------------------
# Auth
# ---------------------------------------------------------------------------

def requires_auth(f):
    @wraps(f)
    def decorated(*args, **kwargs):
        if not session.get('authenticated'):
            return redirect(url_for('login', next=request.path))
        return f(*args, **kwargs)
    return decorated


# Endpoints that would defeat the point of redirecting back after a login.
_NEXT_URL_DENY = {'login', 'logout', 'onboarding'}


def safe_next_url(candidate: str, fallback_endpoint: str = 'manual_webhook') -> str:
    """Resolve `candidate` to a route this app actually serves.

    The value returned is always built by url_for() from an endpoint name
    matched against our own URL map — the caller's text is never echoed into
    the redirect — so a crafted `next` cannot send the user off-site.
    """
    default = url_for(fallback_endpoint)
    if not candidate:
        return default
    path = urllib.parse.urlsplit(candidate.strip()).path
    if not path.startswith('/') or path.startswith('//'):
        return default
    try:
        endpoint, values = app.url_map.bind(request.host).match(path, method='GET')
    except Exception:
        return default
    if endpoint in _NEXT_URL_DENY:
        return default
    try:
        return url_for(endpoint, **values)
    except Exception:
        return default


# ---------------------------------------------------------------------------
# Rclone
# ---------------------------------------------------------------------------

def rclone_vfs_refresh(host_path: str, label: str):
    """Clear and async-refresh the rclone VFS cache for the given path.
    No-op when USE_RCLONE is false."""
    if not USE_RCLONE:
        return
    if not RCLONE_RC_URL:
        log.warning("[%s] [RCLONE] USE_RCLONE=true but RCLONE_RC_URL is not set — skipping.", label)
        return

    auth = (RCLONE_RC_USER, RCLONE_RC_PASS) if RCLONE_RC_USER else None
    full = host_path.rstrip('/')
    root = RCLONE_MOUNT_ROOT.rstrip('/')

    if root and full.startswith(root):
        target = full[len(root):].lstrip('/')
    else:
        target = full
        if root:
            log.warning("[%s] [RCLONE] Path '%s' is not under mount root '%s'", label, full, root)

    try:
        log.info("[%s] [RCLONE] Forget: '%s'", label, target)
        requests.post(f"{RCLONE_RC_URL}/vfs/forget",
                      json={"dir": target}, auth=auth, timeout=15)

        log.info("[%s] [RCLONE] Refresh (async): '%s'", label, target)
        res = requests.post(f"{RCLONE_RC_URL}/vfs/refresh",
                            json={"dir": target, "recursive": True, "_async": True},
                            auth=auth, timeout=15)
        if res.ok:
            log.info("[%s] [RCLONE] Queued job %s", label, res.json().get('jobid'))
        else:
            log.error("[%s] [RCLONE] Error %d: %s", label, res.status_code, res.text)
    except requests.RequestException as exc:
        log.error("[%s] [RCLONE] Connection error: %s", label, exc)


# ---------------------------------------------------------------------------
# Notifications
# ---------------------------------------------------------------------------
# A sync failure is otherwise invisible until somebody opens the dashboard.
# NOTIFY_URLS lists one or more targets; NOTIFY_ON decides which results are
# worth sending.
#
# Each target is handed to Apprise first, which covers 100+ services and also
# understands raw Discord, Slack and ntfy webhook URLs. Whatever Apprise won't
# parse — a bare Gotify `/message?token=` URL, or any endpoint that just wants
# JSON — falls through to the built-in HTTP sender below, which is also the
# whole path when Apprise isn't installed.

_NOTIFY_TIMEOUT = 10


def _host_is(host: str, *domains: str) -> bool:
    """True when `host` is exactly one of `domains`, or a subdomain of one.

    A substring test would accept `discord.com.example.net` as Discord, so
    every comparison is anchored to a full label boundary.
    """
    return any(host == d or host.endswith("." + d) for d in domains)


def _notify_provider(url: str) -> str:
    """Infer the notification service from its URL.

    Detection is intentionally simple and documented in the README so users can
    predict it: Discord and Slack are matched on their webhook hostnames,
    Gotify on its '/message' endpoint, ntfy on 'ntfy' appearing in the host.
    Anything else gets a plain JSON POST.
    """
    try:
        parts = urllib.parse.urlsplit(url)
    except ValueError:
        return "generic"
    host, path = (parts.hostname or "").lower(), (parts.path or "").lower()
    if _host_is(host, "discord.com", "discordapp.com"):
        return "discord"
    if _host_is(host, "hooks.slack.com"):
        return "slack"
    if path.rstrip("/").endswith("/message"):
        return "gotify"
    if _host_is(host, "ntfy.sh") or "ntfy" in host.split("."):
        return "ntfy"
    return "generic"


def _notification_content(entry: dict) -> tuple:
    """Build (title, plain-text body) for a completed sync."""
    failed = entry.get("status") == "error"
    label  = entry.get("label", "SYNC")
    path   = entry.get("path", "")

    if entry.get("test"):
        return ("Media Servarr Sync — test notification",
                "If you can read this, notifications are configured correctly.")

    title = f"{'Sync failed' if failed else 'Sync complete'} — {label}"

    lines = [f"Path: {path}"]
    episode_display, _, _ = _parse_episode_field(entry.get("episode", ""))
    if episode_display:
        lines.append(f"Episode: {episode_display}")
    if entry.get("quality"):
        lines.append(f"Quality: {entry['quality']}")
    if entry.get("quality_profile"):
        lines.append(f"Profile: {entry['quality_profile']}")
    try:
        formats = json.loads(entry.get("custom_formats") or "[]")
    except (json.JSONDecodeError, ValueError):
        formats = []
    if formats:
        lines.append("Custom formats: " + ", ".join(str(f) for f in formats))
    lines.append(f"Took: {entry.get('duration_s', 0)}s")
    if failed and entry.get("error"):
        lines.append(f"Error: {entry['error']}")
    return title, "\n".join(lines)


def _notification_payload(provider: str, entry: dict, title: str, body: str):
    """Return (json_body, data_body, headers) for the given provider."""
    failed = entry.get("status") == "error"

    if provider == "discord":
        payload = {
            "username": "Media Servarr Sync",
            "embeds": [{
                "title": title,
                "description": body,
                "color": 0xF87171 if failed else 0x4ADE80,
            }],
        }
        # Discord does not notify anyone for a mention that appears only
        # inside an embed, so lift it out into `content` as well.
        mention = notify_mention_for(entry, "discord")
        if mention:
            payload["content"] = mention
        return payload, None, None

    if provider == "slack":
        return {"text": f"*{title}*\n{body}"}, None, None

    if provider == "gotify":
        return {"title": title, "message": body,
                "priority": 8 if failed else 4}, None, None

    if provider == "ntfy":
        return None, body.encode("utf-8"), {
            "Title":    title,
            "Priority": "high" if failed else "default",
            "Tags":     "rotating_light" if failed else "white_check_mark",
        }

    # Generic: the full structured result, for anything self-hosted.
    try:
        formats = json.loads(entry.get("custom_formats") or "[]")
    except (json.JSONDecodeError, ValueError):
        formats = []
    return {
        "event":           "sync",
        "title":           title,
        "message":         body,
        "status":          entry.get("status", ""),
        "label":           entry.get("label", ""),
        "path":            entry.get("path", ""),
        "episode":         _parse_episode_field(entry.get("episode", ""))[0],
        "quality":         entry.get("quality", ""),
        "quality_profile": entry.get("quality_profile", ""),
        "custom_formats":  formats,
        "duration_s":      entry.get("duration_s", 0),
        "error":           entry.get("error", ""),
        "mention":         notify_mention_for(entry, "generic"),
        "ts":              entry.get("ts", now_local().isoformat()),
    }, None, None


# Mention tokens already written in a service's own syntax are passed through
# untouched: <@123> / <@&123> (Discord), <!here> / <!subteam^S1> (Slack).
_MENTION_READY_RE = re.compile(r'^<[@!][&^]?[\w^]+>$')


def parse_notify_mentions(raw: str) -> list:
    """Parse NOTIFY_MENTION into (kind, value) pairs.

    Accepts a comma- or space-separated list in a portable shorthand, so the
    same setting can be rendered correctly for whichever services are
    configured:

        @everyone / @here      broadcast to the channel
        user:<id>              a specific user
        role:<id>              a role / user group
        <@123>, <!here>        already service syntax — passed through as-is
        @someone               any other text — passed through literally

    kind is one of: everyone, here, user, role, ready, text.
    """
    out = []
    for token in re.split(r'[,\s]+', (raw or '').strip()):
        token = token.strip()
        if not token:
            continue
        low = token.lower()
        if low in ('@everyone', 'everyone'):
            pair = ('everyone', '')
        elif low in ('@here', 'here'):
            pair = ('here', '')
        elif low.startswith('user:'):
            pair = ('user', token[5:].strip())
        elif low.startswith('role:'):
            pair = ('role', token[5:].strip())
        elif _MENTION_READY_RE.match(token):
            pair = ('ready', token)
        else:
            pair = ('text', token)
        if pair[0] in ('user', 'role') and not pair[1]:
            continue            # "user:" with nothing after it
        if pair not in out:
            out.append(pair)
    return out


def render_notify_mentions(mentions: list, provider: str) -> str:
    """Render parsed mentions in `provider`'s own syntax.

    Discord and Slack each have their own markup for users, roles and
    channel-wide pings. Anywhere else an id is meaningless noise, so only the
    readable forms survive — a bare `<@1234>` in an ntfy push would just be
    clutter.

    Notifiarr relays to Discord through its own bot, and Apprise only pings
    for it by finding Discord markup (`<@id>`, `<@&id>`) in the message body,
    so it gets Discord syntax.
    """
    if provider == 'notifiarr':
        provider = 'discord'
        relay = True             # Slack markup would be literal text there
    else:
        relay = False
    parts = []
    for kind, value in mentions:
        if kind == 'ready':
            # Angle-bracket markup is Discord/Slack-specific by construction;
            # elsewhere it would render as literal clutter.
            if relay:
                rendered = value if value.startswith('<@') else ''
            else:
                rendered = value if provider in ('discord', 'slack') else ''
        elif provider == 'discord':
            rendered = {'everyone': '@everyone', 'here': '@here',
                        'user': f'<@{value}>', 'role': f'<@&{value}>',
                        'text': value}[kind]
        elif provider == 'slack':
            rendered = {'everyone': '<!everyone>', 'here': '<!here>',
                        'user': f'<@{value}>', 'role': f'<!subteam^{value}>',
                        'text': value}[kind]
        else:
            # No mention markup to speak of — keep what a human can read.
            rendered = {'everyone': '@everyone', 'here': '@here',
                        'text': value}.get(kind, '')
        if rendered and rendered not in parts:
            parts.append(rendered)
    return ' '.join(parts)


def notify_target_provider(url: str) -> str:
    """Identify the service behind a target, by scheme or by host."""
    scheme = url.split('://', 1)[0].lower() if '://' in url else ''
    if scheme in ('http', 'https'):
        return _notify_provider(url)
    if scheme.startswith('discord'):
        return 'discord'
    if scheme.startswith('slack'):
        return 'slack'
    if scheme.startswith('notifiarr'):
        return 'notifiarr'
    if scheme.startswith('gotify'):
        return 'gotify'
    if scheme.startswith('ntfy'):
        return 'ntfy'
    return 'generic'


def notify_mention_for(entry: dict, provider: str) -> str:
    """The mention text to attach to this notification, or "".

    A test notification always carries it — otherwise, with the default
    failures-only setting, there would be no way to check the tag works.
    """
    if not NOTIFY_MENTION:
        return ""
    if not entry.get("test") and NOTIFY_MENTION_ON == "error" \
            and entry.get("status") != "error":
        return ""
    return render_notify_mentions(parse_notify_mentions(NOTIFY_MENTION), provider)


def parse_notify_urls(raw: str) -> list:
    """Split a NOTIFY_URLS value into individual targets.

    Comma- and newline-separated lists are both accepted, so a single-line env
    var and the multi-line Settings field behave the same. Commas match
    Apprise's own convention for listing targets.
    """
    if not raw:
        return []
    out = []
    for chunk in re.split(r'[,\r\n]+', raw):
        target = chunk.strip()
        if target and target not in out:
            out.append(target)
    return out


def redact_notify_url(url: str) -> str:
    """Reduce a target to something safe to log or show in the UI.

    Notification URLs carry bearer tokens in the host, path or query
    (`discord://id/TOKEN`, `?token=…`), so only the scheme — plus the host for
    plain webhooks, where it identifies the target without being the secret —
    is ever echoed back.
    """
    try:
        parts = urllib.parse.urlsplit(url)
    except ValueError:
        return "(invalid url)"
    if not parts.scheme:
        return "(invalid url)"
    if parts.scheme in ("http", "https") and parts.hostname:
        return f"{parts.scheme}://{parts.hostname}"
    return f"{parts.scheme}://…"


def notify_url_supported(url: str) -> bool:
    """True when some sender can deliver to this target.

    Used to validate the Settings field: Apprise rejects a URL whose scheme it
    doesn't know or whose credentials are malformed, and anything left has to
    be a plain http(s) webhook for the built-in sender to use.
    """
    if _apprise_accepts(url):
        return True
    if url.lower().startswith("notifiarr://"):
        key, channels, _source, _event = parse_notifiarr_url(url)
        return bool(key and channels)
    return url.lower().startswith(("http://", "https://"))


def _apprise_accepts(url: str) -> bool:
    """True when Apprise is installed and can parse this target."""
    if apprise is None:
        return False
    try:
        return bool(apprise.Apprise().add(url))
    except Exception:
        return False


def _send_via_apprise(entry: dict, url: str, title: str, body: str) -> tuple:
    """Deliver through Apprise. Returns (handled, ok, detail).

    `handled` is False when Apprise isn't available or doesn't recognise the
    target, which hands it to the HTTP sender instead.
    """
    if apprise is None:
        return False, False, ""
    try:
        apobj = apprise.Apprise()
        if not apobj.add(url):
            return False, False, ""
    except Exception:
        return False, False, ""

    notify_type = (apprise.NotifyType.FAILURE if entry.get("status") == "error"
                   else apprise.NotifyType.SUCCESS)
    try:
        ok = apobj.notify(title=title, body=body, notify_type=notify_type,
                          body_format=apprise.NotifyFormat.TEXT)
    except Exception as exc:
        log.warning("[NOTIFY] Apprise error for %s: %s", redact_notify_url(url), exc)
        return True, False, "the notification service raised an error"
    if not ok:
        return True, False, "the notification service rejected the message"
    return True, True, "apprise"


def _send_via_http(entry: dict, url: str, title: str, body: str) -> tuple:
    """POST to a plain webhook. Returns (ok, detail).

    Also the fallback for every target when Apprise isn't installed, so the
    per-provider payload shaping below still matters.
    """
    if not url.lower().startswith(("http://", "https://")):
        return False, "unsupported URL scheme"

    provider = _notify_provider(url)
    json_body, data_body, headers = _notification_payload(provider, entry, title, body)
    try:
        res = requests.post(url, json=json_body, data=data_body, headers=headers,
                            timeout=_NOTIFY_TIMEOUT)
    except requests.RequestException as exc:
        log.warning("[NOTIFY] %s request to %s failed: %s", provider, redact_notify_url(url), exc)
        return False, f"could not reach the {provider} endpoint"

    if not res.ok:
        log.warning("[NOTIFY] %s at %s returned HTTP %d: %s", provider,
                    redact_notify_url(url), res.status_code, res.text[:200])
        return False, f"{provider} returned HTTP {res.status_code}"
    return True, provider


# Notifiarr's endpoint for Apprise-style messages — the one Apprise itself
# posts to, so a key that works through Apprise works here unchanged.
_NOTIFIARR_API_URL = "https://notifiarr.com/api/v1/notification/apprise"
_NOTIFIARR_CHANNEL_SPLIT_RE = re.compile(r"[ \t\r\n,#\\/]+")
_DISCORD_MENTION_ID_RE = re.compile(r"<@(&?)(\d+)>")


def parse_notifiarr_url(url: str) -> tuple:
    """Read a notifiarr:// URL into (api_key, channels, source, event).

    Accepts everything Apprise does, so one URL works with either delivery
    setting:  notifiarr://KEY/#CHANNEL[/#CHANNEL…][?source=…&event=…&to=…]
    ?apikey= or ?key= may carry the key instead, making the host a channel.
    """
    rest = url.split("://", 1)[1] if "://" in url else ""
    rest, _, query = rest.partition("?")
    qs = urllib.parse.parse_qs(query)
    host, _, path = rest.partition("/")
    parts = [p for p in _NOTIFIARR_CHANNEL_SPLIT_RE.split(urllib.parse.unquote(path)) if p]
    key = (qs.get("apikey") or qs.get("key") or [""])[0]
    if key:
        parts.insert(0, host)
    else:
        key = urllib.parse.unquote(host)
    for to in qs.get("to", []):
        parts += [p for p in _NOTIFIARR_CHANNEL_SPLIT_RE.split(to) if p]
    channels = []
    for p in parts:
        if p.isascii() and p.isdigit() and int(p) not in channels:
            channels.append(int(p))
    source = (qs.get("source") or qs.get("from") or [""])[0]
    event = safe_int((qs.get("event") or ["0"])[0], 0, minimum=0)
    return key, channels, source, event


def send_via_notifiarr(entry: dict, url: str, title: str, body: str,
                       mention: str) -> tuple:
    """POST straight to Notifiarr instead of through Apprise. Returns (ok, detail).

    The payload is the one Apprise builds, with two differences: the line
    above the embed starts with NOTIFIARR_MENTION_EMOJI rather than a fixed 👉,
    and the mention isn't repeated in the embed's description. Notifiarr's bot
    pings from `ping`, which holds one user and one role, so the first of each
    in `mention` is used.
    """
    key, channels, source, event = parse_notifiarr_url(url)
    if not key:
        return False, "no Notifiarr API key in the URL"
    if not channels:
        return False, "no Notifiarr channel in the URL"

    ping = {"pingUser": 0, "pingRole": 0}
    for is_role, ident in _DISCORD_MENTION_ID_RE.findall(mention):
        slot = "pingRole" if is_role else "pingUser"
        if not ping[slot]:
            ping[slot] = ident        # a string, as Apprise sends it
    content = f"{NOTIFIARR_MENTION_EMOJI} {mention}".strip() if mention else ""
    failed = entry.get("status") == "error"
    headers = {
        "User-Agent": "Media-Servarr-Sync",
        "Content-Type": "application/json",
        "Accept": "text/plain",
        "X-api-Key": key,
    }

    errors = []
    for channel in channels:
        payload = {
            "source": source or "Media Servarr Sync",
            "type": "failure" if failed else "success",
            "notification": {
                "update": bool(event),
                "name": "Media Servarr Sync",
                "event": str(event) if event else "",
            },
            "discord": {
                "color": "#A32037" if failed else "#3AA337",
                "ping": ping,
                "text": {
                    "title": title,
                    "content": content,
                    "description": body,
                    "footer": "Media Servarr Sync",
                },
                "ids": {"channel": channel},
            },
        }
        try:
            res = requests.post(_NOTIFIARR_API_URL, data=json.dumps(payload),
                                headers=headers, timeout=_NOTIFY_TIMEOUT)
        except requests.RequestException as exc:
            log.warning("[NOTIFY] notifiarr request for %s failed: %s",
                        redact_notify_url(url), exc)
            errors.append("could not reach Notifiarr")
            continue
        if not res.ok:
            log.warning("[NOTIFY] notifiarr returned HTTP %d for %s: %s",
                        res.status_code, redact_notify_url(url), res.text[:200])
            errors.append(f"notifiarr returned HTTP {res.status_code}")
    if errors:
        return False, "; ".join(dict.fromkeys(errors))
    return True, "notifiarr"


def send_notification(entry: dict, urls: str = "") -> tuple:
    """Deliver one notification to every configured target.

    Returns (ok, detail) and never raises. `ok` is True when at least one
    target accepted the notification — one dead webhook shouldn't hide the
    fact that the others were reached. `detail` is safe to show in the UI:
    every target is redacted to scheme (and host, for plain webhooks).
    """
    targets = parse_notify_urls(urls or NOTIFY_URLS)
    if not targets:
        return False, "no notification URL configured"

    title, body = _notification_content(entry)
    sent, failures = [], []

    for target in targets:
        # Each service spells mentions differently, so render per target and
        # put it on its own first line. On Discord this lands in the payload's
        # top-level `content`, which is what actually triggers a ping.
        provider = notify_target_provider(target)
        mention = notify_mention_for(entry, provider)
        target_body = f"{mention}\n{body}" if mention else body

        if provider == "notifiarr" and (NOTIFIARR_DELIVERY == "direct" or apprise is None):
            # Also the only way to reach Notifiarr when Apprise isn't installed.
            ok, detail = send_via_notifiarr(entry, target, title, body, mention)
        else:
            handled, ok, detail = _send_via_apprise(entry, target, title, target_body)
            if not handled:
                ok, detail = _send_via_http(entry, target, title, target_body)
        if ok:
            sent.append(redact_notify_url(target))
        else:
            failures.append(f"{redact_notify_url(target)} ({detail})")

    if sent:
        log.info("[NOTIFY] Sent %s notification to %d/%d target(s): %s",
                 entry.get("status", "test"), len(sent), len(targets), ", ".join(sent))
    if failures:
        log.warning("[NOTIFY] %d/%d target(s) failed: %s",
                    len(failures), len(targets), "; ".join(failures))

    if not sent:
        return False, "; ".join(failures)
    if failures:
        return True, f"{len(sent)} of {len(targets)} targets (failed: {'; '.join(failures)})"
    # All targets succeeded: name the single one, or just count them.
    return True, sent[0] if len(sent) == 1 else f"all {len(sent)} targets"


def notify_sync_result(entry: dict) -> None:
    """Queue a notification for a finished sync, honouring NOTIFY_ON.

    Dispatched on its own daemon thread: a slow or unreachable webhook must
    never hold up the single sync worker. A failure is also pushed to the
    iPhones that asked for alerts, whatever NOTIFY_ON says: they opted in.
    """
    if entry.get("status") == "error" and push_configured():
        threading.Thread(target=push_sync_failure, args=(dict(entry),),
                         daemon=True, name="push").start()
    if not NOTIFY_URLS or NOTIFY_ON == "off":
        return
    if NOTIFY_ON == "error" and entry.get("status") != "error":
        return
    threading.Thread(target=send_notification, args=(dict(entry),),
                     daemon=True, name="notify").start()


# ---------------------------------------------------------------------------
# Background worker
# ---------------------------------------------------------------------------

def sync_worker():
    log.info("Sync worker started")
    while _worker_alive.is_set():
        try:
            task: SyncTask = sync_queue.get(timeout=1)
        except queue.Empty:
            continue

        start = time.monotonic()
        status = "ok"
        error_msg = ""

        try:
            # Optional delay (e.g. wait for Sonarr to finish writing)
            if WEBHOOK_DELAY > 0:
                elapsed = time.monotonic() - task.queued_at
                remaining = WEBHOOK_DELAY - elapsed
                if remaining > 0:
                    log.info("[%s] [DELAY] Waiting %.0fs before processing...", task.label, remaining)
                    time.sleep(remaining)

            # Rclone VFS cache
            rclone_vfs_refresh(task.rclone_host_path, task.label)

            # Minimum file age check
            if MINIMUM_AGE > 0:
                check = task.age_check_path.rstrip('/')
                if os.path.exists(check):
                    age = time.time() - os.path.getmtime(check)
                    wait = MINIMUM_AGE - age
                    if wait > 0:
                        log.info("[%s] [AGE] File too young, waiting %ds...", task.label, int(wait))
                        time.sleep(wait)
                else:
                    log.warning("[%s] [AGE] Path not visible in container: %s", task.label, check)

            # Plex scan with retry on timeout
            plex_instance = get_plex()
            if plex_instance is None:
                # Nothing was scanned, so this is not a success. Reporting 'ok'
                # here meant a Plex outage filled the history with green rows
                # and — under the default NOTIFY_ON=error — sent no alert at all.
                raise RuntimeError("Plex is not reachable, no scan was performed")

            item = None
            for attempt in range(1, 4):
                try:
                    library = plex_instance.library.sectionByID(task.section_id)
                    log.info("[%s] [SCAN] Attempt %d/3 → %s", task.label, attempt, task.mapped_folder)
                    library.update(path=task.mapped_folder)

                    time.sleep(20)
                    item = _find_plex_item(plex_instance, library, task)
                    if not item:
                        log.warning("[%s] [METADATA] Item not found in library DB.", task.label)
                    break

                except Exception as exc:
                    if "timeout" in str(exc).lower() and attempt < 3:
                        log.warning("[%s] [PLEX] Timeout on attempt %d, retrying in 10s...", task.label, attempt)
                        # Reconnect in case the connection went stale
                        invalidate_plex()
                        plex_instance = get_plex()
                        if plex_instance is None:
                            raise RuntimeError("Plex is not reachable, no scan was performed") from exc
                        time.sleep(10)
                    else:
                        raise

            # Outside the retry loop on purpose: analysis is a follow-up
            # request, so a slow one must not rescan the folder or fail a
            # scan that already worked.
            if item:
                _analyze_imported(item, task)

        except Exception as exc:
            status = "error"
            error_msg = str(exc)
            log.error("[%s] [ERROR] %s", task.label, exc)
        finally:
            with _in_flight_lock:
                _in_flight.pop(task.mapped_folder, None)
                if SYNC_COOLDOWN > 0:
                    _cooldown[task.mapped_folder] = time.monotonic() + SYNC_COOLDOWN

            duration = round(time.monotonic() - start, 1)
            log.info("[%s] [DONE] %s in %.1fs: %s", task.label,
                     "Synced" if status == "ok" else "Failed", duration, task.mapped_folder)
            entry = {
                "ts": now_local().isoformat(),
                "label": task.label,
                "path": task.mapped_folder,
                "status": status,
                "error": error_msg,
                "duration_s": duration,
                "episode": task.episode,
                "quality": task.quality,
                "custom_formats": task.custom_formats,
                "quality_profile": task.quality_profile,
                "raw_path": task.raw_path,
                "retry_of": task.retry_of,
                "auto_retry": task.auto_retry,
            }
            entry["id"] = history.add(entry)
            notify_sync_result(entry)
            sync_queue.task_done()

    log.info("Sync worker stopped")


def _sleep_interruptible(secs: float) -> None:
    """Sleep for up to `secs` seconds, waking early if _worker_alive is cleared."""
    deadline = time.monotonic() + secs
    while _worker_alive.is_set() and time.monotonic() < deadline:
        time.sleep(1)


def custom_format_refresh_scheduler() -> None:
    """Background thread: refresh the custom-format cache from Sonarr/Radarr every hour.

    Runs an initial population 15 seconds after startup (giving the arrs time
    to be reachable), then repeats every hour.  Shutdown is honoured within one
    second via the shared _worker_alive event.
    """
    log.info("Custom format scheduler started")
    _sleep_interruptible(15)

    while _worker_alive.is_set():
        for arr_type in ('sonarr', 'radarr'):
            _refresh_custom_formats(arr_type)
        _sleep_interruptible(3600)

    log.info("Custom format scheduler stopped")


# Failed rows the auto-retry scheduler tried and couldn't queue (no section
# mapping any more, or rclone without the original path). Checked again only
# after a restart, so they aren't re-attempted and logged every 30 seconds.
_auto_retry_given_up: set = set()


def _auto_retry_pending() -> dict:
    """{row id: (due_at, attempt)} when auto retry is on, else {}."""
    if not AUTO_RETRY:
        return {}
    return history.auto_retry_pending(AUTO_RETRY_DELAY, AUTO_RETRY_ATTEMPTS)


def auto_retry_pass(now: float = None) -> int:
    """Queue every failed sync whose automatic retry is due. Returns how many were queued.

    The history decides what's due (see SyncHistory.auto_retry_pending), so
    nothing is lost on a restart. A failure whose folder is already queued, or
    whose retry is running, is left for a later pass.
    """
    if not AUTO_RETRY:
        return 0
    now = time.time() if now is None else now
    pending = history.auto_retry_pending(AUTO_RETRY_DELAY, AUTO_RETRY_ATTEMPTS, now)
    with _in_flight_lock:
        retrying = {t.retry_of for t in _in_flight.values() if t.retry_of}
        busy = set(_in_flight)
    queued = 0
    for row_id, (due_at, attempt) in sorted(pending.items()):
        if due_at > now or row_id in _auto_retry_given_up:
            continue
        entry = history.get(row_id)
        if not entry:
            continue
        if (entry.get("retry_of") or row_id) in retrying or entry["path"] in busy:
            continue
        status, message, _ = _queue_retry(entry, auto=True)
        if status == "queued":
            queued += 1
            log.info("[%s] [AUTO-RETRY] Attempt %d of %d for failed sync #%d",
                     entry["label"], attempt, AUTO_RETRY_ATTEMPTS, row_id)
        elif status != "deduplicated":
            _auto_retry_given_up.add(row_id)
            log.warning("[%s] [AUTO-RETRY] Not retrying failed sync #%d: %s",
                        entry["label"], row_id, message)
    return queued


def auto_retry_scheduler() -> None:
    """Background thread: every 30 seconds, queue the failed syncs that are due a retry."""
    log.info("Auto-retry scheduler started")
    _sleep_interruptible(30)
    while _worker_alive.is_set():
        try:
            auto_retry_pass()
        except Exception as exc:
            log.error("[AUTO-RETRY] Check failed: %s", exc)
        _sleep_interruptible(30)
    log.info("Auto-retry scheduler stopped")


def invite_expiry_scheduler() -> None:
    """Background thread: auto-revoke expired Plex access grants once per hour."""
    log.info("Invite expiry scheduler started")
    _sleep_interruptible(60)
    while _worker_alive.is_set():
        try:
            expired = invite_db.get_expired_grants()
            for grant in expired:
                try:
                    plex_instance = get_plex()
                    if plex_instance:
                        account = plex_instance.myPlexAccount()
                        account.removeFriend(grant['plex_username'])
                        log.info("[INVITE] Auto-revoked expired access for '%s'", grant['plex_username'])
                    invite_db.revoke_grant(grant['id'])
                except Exception as exc:
                    log.warning("[INVITE] Error auto-revoking '%s': %s",
                                grant.get('plex_username'), exc)
        except Exception as exc:
            log.error("[INVITE] Expiry scheduler error: %s", exc)
        _sleep_interruptible(3600)
    log.info("Invite expiry scheduler stopped")


def _find_plex_item(plex_instance, library, task: SyncTask):
    """Try to locate the newly-scanned item in Plex via path query then title search."""
    search_path = task.mapped_folder.rstrip('/')
    folder_name = os.path.basename(search_path)
    clean_title = re.sub(r'\s*[\(\{\[].*', '', folder_name).strip()

    for i in range(6):
        log.info("[%s] [METADATA] Lookup %d/6 for '%s'", task.label, i + 1, clean_title)
        try:
            encoded = urllib.parse.quote(search_path)
            xml = plex_instance.query(f"/library/sections/{task.section_id}/all?path={encoded}")
            container = MediaContainer(plex_instance, xml)
            if container.metadata:
                return container.metadata[0]
        except Exception as exc:
            if "timeout" in str(exc).lower():
                raise

        # Fallback: title search + path match
        try:
            for res in library.search(title=clean_title):
                locs = res.locations if hasattr(res, 'locations') else []
                if not locs and hasattr(res, 'media'):
                    locs = [p.file for m in res.media for p in m.parts]
                if any(search_path in loc for loc in locs):
                    return res
        except Exception:
            pass

        time.sleep(20)

    return None


def _episode_filenames(ep_str: str) -> list:
    """The file names in a task's episode field, whichever format it holds."""
    if not ep_str:
        return []
    try:
        parsed = json.loads(ep_str)
    except (json.JSONDecodeError, ValueError):
        parsed = None
    if isinstance(parsed, list):
        names = [e.get('f', '') if isinstance(e, dict) else e for e in parsed]
        return [n for n in names if isinstance(n, str) and n]
    if re.fullmatch(r'\d+ episodes?', ep_str.strip()):
        return []                       # only a count was recorded
    return [ep_str]


def _analyze_imported(item, task: SyncTask) -> None:
    """Ask Plex to analyze what this sync imported. Best effort: never fails it.

    For TV, `item` is the whole show, and analyzing a show makes Plex analyze
    every episode it has. On a long-running series that takes minutes, long
    enough to hit PLEX_TIMEOUT, and the timeout used to fail the sync and
    rescan the folder twice more although the scan had worked. So only the
    episodes whose files this sync was about are analyzed. With none known (a
    manual scan, a count-only batch), Plex's own media analysis covers them.
    """
    try:
        if getattr(item, 'type', '') == 'show':
            wanted = {os.path.basename(n.replace('\\', '/')).lower()
                      for n in _episode_filenames(task.episode)}
            if not wanted:
                log.info("[%s] [METADATA] Found '%s'; no specific episodes to analyze, "
                         "leaving that to Plex", task.label, item.title)
                return
            targets = [ep for ep in item.episodes()
                       if any(os.path.basename((loc or '').replace('\\', '/')).lower() in wanted
                              for loc in getattr(ep, 'locations', []) or [])]
            if not targets:
                log.info("[%s] [METADATA] Found '%s', but not the imported episode files yet; "
                         "skipping analysis", task.label, item.title)
                return
        else:
            targets = [item]
        for target in targets:
            name = item.title
            if target is not item:
                name = f"{item.title} {getattr(target, 'seasonEpisode', '') or target.title}"
            log.info("[%s] [METADATA] Analyzing '%s'", task.label, name)
            target.analyze()
    except Exception as exc:
        log.warning("[%s] [METADATA] Analysis request failed; the scan itself succeeded: %s",
                    task.label, exc)


# ---------------------------------------------------------------------------
# Webhook processing
# ---------------------------------------------------------------------------

# Skip events where no useful scan can be performed:
#   Grab              — file is queued in the download client, not on disk yet
#   EpisodeFileDelete / MovieFileDelete — the deleted file's path ends up in
#                       `episodeFile`, which would record the OLD filename in
#                       history; upgrades are covered by the subsequent Download event
#   SeriesDelete / MovieDelete — entire series/movie removed; Plex scheduled scans
#                       will eventually catch this, a targeted partial scan won't help
_SKIP = {
    'Grab',
    'EpisodeFileDelete', 'EpisodeFileDeleted', 'SeriesDelete',   # Sonarr
    'MovieFileDelete',   'MovieFileDeleted',   'MovieDelete',     # Radarr
}

def _merge_episode_counts(existing: str, incoming: str) -> str:
    """Accumulate episode info when duplicate webhooks arrive for the same folder.

    Supports two storage formats:
    - Rich: JSON list of {"f": filename, "q": quality, "cf": [formats]} dicts
    - Legacy: JSON list of filename strings, or plain "N episodes" count string

    Rich objects from different webhooks are merged by episode key (SxxExx).
    If either side is rich, the result is always rich.
    """
    def _ep_key(name: str) -> str | None:
        m = re.search(r'[Ss](\d+)[Ee](\d+)', name)
        return f"S{int(m.group(1)):02d}E{int(m.group(2)):02d}" if m else None

    def _parse(ep: str) -> tuple:
        """Return (rich_list, plain_list, count_only)."""
        if not ep:
            return [], [], 0
        try:
            parsed = json.loads(ep)
            if isinstance(parsed, list) and parsed:
                if isinstance(parsed[0], dict):
                    return parsed, [], len(parsed)
                return [], [x for x in parsed if isinstance(x, str)], len(parsed)
        except (json.JSONDecodeError, ValueError):
            pass
        m = re.match(r'^(\d+) episodes?$', ep.strip())
        if m:
            return [], [], int(m.group(1))
        return [], [ep], 1  # single filename string

    ex_rich, ex_plain, ex_count = _parse(existing)
    in_rich, in_plain, in_count = _parse(incoming)

    # If either side carries rich objects, merge as rich
    if ex_rich or in_rich:
        merged: list = list(ex_rich)
        seen = {_ep_key(e['f']): i for i, e in enumerate(merged) if _ep_key(e['f'])}
        # Promote any plain strings from the other side to minimal rich objects
        for name in ex_plain:
            if not any(e['f'] == name for e in merged):
                k = _ep_key(name)
                if k and k not in seen:
                    seen[k] = len(merged)
                merged.append({"f": name, "q": "", "cf": []})
        for obj in in_rich:
            k = _ep_key(obj['f'])
            if k and k in seen:
                continue  # already have this episode — keep first-seen metadata
            if not any(e['f'] == obj['f'] for e in merged):
                if k:
                    seen[k] = len(merged)
                merged.append(obj)
        for name in in_plain:
            k = _ep_key(name)
            if k and k in seen:
                continue
            if not any(e['f'] == name for e in merged):
                if k:
                    seen[k] = len(merged)
                merged.append({"f": name, "q": "", "cf": []})
        return json.dumps(merged)

    # Legacy path: plain filename lists / counts
    if ex_plain or in_plain:
        seen_keys = {_ep_key(ep) for ep in ex_plain}
        merged_plain = list(ex_plain)
        for ep in in_plain:
            k = _ep_key(ep)
            if k is None or k not in seen_keys:
                merged_plain.append(ep)
                if k:
                    seen_keys.add(k)
        if len(merged_plain) == 1:
            return merged_plain[0]
        return json.dumps(merged_plain)

    total = ex_count + in_count
    return f"{total} episodes" if total != 1 else (existing or incoming)


def _parse_episode_field(ep_str: str) -> tuple:
    """Parse a stored episode field into (display_str, episode_list, is_rich).

    Returns:
        display_str  — human-readable label ("2 episodes", filename, or "")
        episode_list — list of rich dicts {"f", "q", "cf"} or plain filename strings;
                       empty when only a count is known
        is_rich      — True when episode_list contains rich dicts with per-file metadata
    """
    if not ep_str:
        return "", [], False
    try:
        parsed = json.loads(ep_str)
        if isinstance(parsed, list) and parsed:
            if isinstance(parsed[0], dict):
                # Rich format: [{"f": filename, "q": quality, "cf": [formats]}, ...]
                display = parsed[0]['f'] if len(parsed) == 1 else f"{len(parsed)} episodes"
                return display, parsed, True
            # Legacy plain-string list
            if len(parsed) == 1:
                return parsed[0], [], False
            return f"{len(parsed)} episodes", parsed, False
    except (json.JSONDecodeError, ValueError):
        pass
    return ep_str, [], False


def _extract_file_meta(file_obj: dict) -> str:
    """Return quality_name from an episodeFile / movieFile dict.

    Sonarr/Radarr webhooks send episodeFile.quality as a plain string (e.g. "WEBDL-1080p").
    The API object form {quality: {name: "..."}} is also handled for completeness.
    Note: customFormats are at the top-level payload, not inside the file object — callers
    must extract those separately from the raw event dict.
    """
    q = file_obj.get('quality')
    if isinstance(q, str):
        return q
    if isinstance(q, dict):
        inner = q.get('quality', {})
        if isinstance(inner, dict):
            return inner.get('name', '') or ''
        if isinstance(inner, str):
            return inner
    return ""


def _merge_qualities(existing: str, incoming: str) -> str:
    """Union two ' / '-separated quality strings, preserving order."""
    seen = []
    for q in (existing or '').split(' / ') + (incoming or '').split(' / '):
        q = q.strip()
        if q and q not in seen:
            seen.append(q)
    return ' / '.join(seen)


def _merge_custom_formats(existing: str, incoming: str) -> str:
    """Union two JSON-encoded custom-format name lists, preserving order."""
    def _to_list(s: str) -> list:
        if not s:
            return []
        try:
            parsed = json.loads(s)
            if isinstance(parsed, list):
                return [x for x in parsed if isinstance(x, str)]
        except (json.JSONDecodeError, ValueError):
            pass
        return []

    merged = list(_to_list(existing))
    seen = set(merged)
    for fmt in _to_list(incoming):
        if fmt not in seen:
            merged.append(fmt)
            seen.add(fmt)
    return json.dumps(merged) if merged else ""


def _flush_cooldown_pending(mapped_folder: str):
    """Queue a task that was deferred during cooldown, once the cooldown has expired."""
    with _in_flight_lock:
        task = _cooldown_pending.pop(mapped_folder, None)
        if not task or mapped_folder in _in_flight:
            return
        task.queued_at = time.monotonic()
        _in_flight[mapped_folder] = task
    sync_queue.put(task)
    log.info("[%s] [COOLDOWN] Deferred scan now queued (depth=%d): %s",
             task.label, sync_queue.qsize(), mapped_folder)


def enqueue_sync(raw_path: str, label: str, episode: str = "",
                 quality: str = "", custom_formats: str = "", quality_profile: str = "",
                 retry_of: int = 0, premapped: bool = False, auto_retry: bool = False):
    """Validate, map, and enqueue a sync task. Returns (response_dict, http_status).

    retry_of: history id of a failed sync being retried from the UI. A retry is
    a deliberate click on something already on disk, so it skips the cooldown
    and WEBHOOK_DELAY that exist to absorb Sonarr/Radarr's webhook bursts.
    premapped: raw_path is a history row's already-mapped folder (a row from
    before raw paths were recorded); used as-is, never mapped a second time.
    auto_retry: queued by auto_retry_scheduler(), recorded so its attempts count.
    """
    if not raw_path:
        return {"status": "skipped", "reason": "empty path"}, 200

    if premapped:
        mapped_folder = raw_path
        rclone_path   = ""          # unknowable without the original path
        raw_path      = ""          # so a retry of this retry stays premapped
    else:
        mapped_folder = apply_path_mapping(raw_path, PATH_REPLACEMENTS, label, is_dir=True)
        rclone_path   = apply_path_mapping(raw_path, RCLONE_PATH_REPLACEMENTS, label, is_dir=False) \
                        if USE_RCLONE else ""
    age_check_path = mapped_folder

    # Section mapping
    comp = mapped_folder.rstrip('/').lower()
    section_id = next(
        (SECTION_MAPPING[p] for p in sorted(SECTION_MAPPING, key=len, reverse=True)
         if path_has_prefix(comp, p)),
        None
    )

    if not section_id:
        log.warning("[%s] [SKIP] No section mapping for '%s'", label, mapped_folder)
        return {"status": "skipped", "reason": "no section mapping"}, 200

    task = SyncTask(
        section_id=section_id,
        raw_path=raw_path,
        rclone_host_path=rclone_path,
        age_check_path=age_check_path,
        mapped_folder=mapped_folder,
        label=label,
        episode=episode,
        quality=quality,
        custom_formats=custom_formats,
        quality_profile=quality_profile,
        retry_of=retry_of,
        auto_retry=auto_retry and bool(retry_of),
    )
    if retry_of:
        task.queued_at = time.monotonic() - WEBHOOK_DELAY

    # Deduplication: if same folder already queued or in cooldown, skip re-queuing
    with _in_flight_lock:
        if mapped_folder in _in_flight:
            existing_task = _in_flight[mapped_folder]
            if episode:
                merged = _merge_episode_counts(existing_task.episode, episode)
                existing_task.episode = merged
                log.info("[%s] [DEDUP] Already queued: %s — merged episode info to '%s'",
                         label, mapped_folder, merged)
            else:
                log.info("[%s] [DEDUP] Already queued: %s", label, mapped_folder)
            # Quality: union all distinct values across deduplicated events
            if quality:
                existing_task.quality = _merge_qualities(existing_task.quality, quality)
            # Profile: keep first non-empty value (profile is per-series, not per-file)
            if not existing_task.quality_profile and quality_profile:
                existing_task.quality_profile = quality_profile
            # Custom formats: union
            if custom_formats:
                existing_task.custom_formats = _merge_custom_formats(
                    existing_task.custom_formats, custom_formats)
            return {"status": "deduplicated"}, 200

        if SYNC_COOLDOWN > 0 and not retry_of:
            _prune_cooldown()
            expiry = _cooldown.get(mapped_folder, 0)
            if time.monotonic() < expiry:
                pending = _cooldown_pending.get(mapped_folder)
                if pending:
                    if episode:
                        pending.episode = _merge_episode_counts(pending.episode, episode)
                    if quality:
                        pending.quality = _merge_qualities(pending.quality, quality)
                    if not pending.quality_profile and quality_profile:
                        pending.quality_profile = quality_profile
                    if custom_formats:
                        pending.custom_formats = _merge_custom_formats(pending.custom_formats, custom_formats)
                    log.info("[%s] [COOLDOWN] Merged into pending post-cooldown scan: %s", label, mapped_folder)
                else:
                    _cooldown_pending[mapped_folder] = task
                    delay = expiry - time.monotonic()
                    timer = threading.Timer(delay, _flush_cooldown_pending, args=(mapped_folder,))
                    timer.daemon = True
                    timer.start()
                    log.info("[%s] [COOLDOWN] Recently synced, deferring follow-up scan %.0fs: %s",
                             label, delay, mapped_folder)
                return {"status": "deferred"}, 200

        # A deferred task may still be waiting on its timer if the cooldown
        # expired before that timer fired. Fold its accumulated metadata into
        # this task rather than letting the timer drop it on the floor.
        stale_pending = _cooldown_pending.pop(mapped_folder, None)
        if stale_pending:
            task.episode = _merge_episode_counts(stale_pending.episode, task.episode)
            task.quality = _merge_qualities(stale_pending.quality, task.quality)
            if not task.quality_profile:
                task.quality_profile = stale_pending.quality_profile
            task.custom_formats = _merge_custom_formats(
                stale_pending.custom_formats, task.custom_formats)
            log.info("[%s] [COOLDOWN] Absorbed deferred scan into new task: %s",
                     label, mapped_folder)

        _in_flight[mapped_folder] = task

    sync_queue.put(task)
    log.info("[%s] [QUEUE] Added (depth=%d): %s", label, sync_queue.qsize(), mapped_folder)
    return {"status": "queued"}, 200


def process_webhook(data: dict, instance_type: str):
    if not data:
        return jsonify({"error": "No payload"}), 400

    event = data.get('eventType', '')

    if event == "Test":
        label_up = instance_type.upper()
        file_obj  = data.get('episodeFile') or data.get('movieFile') or {}
        raw_qual  = file_obj.get('quality', 'NOT PRESENT in episodeFile/movieFile')
        raw_cf    = data.get('customFormats', 'NOT PRESENT at top level')
        log.info("[%s] Test webhook received — quality=%r  customFormats=%r  payload_keys=%s",
                 label_up, raw_qual, raw_cf, sorted(data.keys()))
        return jsonify({"status": "test_success"}), 200

    if event in _SKIP:
        log.info("[%s] Skipping event type '%s' (no scan needed)", instance_type.upper(), event)
        return jsonify({"status": "skipped", "reason": "event type not handled"}), 200

    label = instance_type.upper()
    log.info("[%s] Processing event type '%s'", label, event)
    raw_path = ""
    episode = ""
    quality = ""
    custom_formats_list: list = []
    _episode_filename = ""        # single filename; used to build rich episode object after cf lookup
    _episode_files_meta: list = []  # [{f, q}] per file for batch episodeFiles events

    if 'movie' in data:
        raw_path = data['movie'].get('folderPath', '')
        mf = data.get('movieFile', {})
        if mf:
            quality = _extract_file_meta(mf)
            rp = mf.get('relativePath', '')
            if rp:
                _episode_filename = rp.replace('\\', '/').split('/')[-1]
                episode = _episode_filename

    elif 'series' in data:
        series_path = data['series'].get('path', '')
        raw_path = series_path  # always scan the show root, never the season subfolder

        # Sonarr uses different keys depending on event type:
        #   episodeFile         — single episode download/delete
        #   episodeFiles        — batch/season-pack download
        #   renamedEpisodeFiles — rename events
        episode_files = []

        # Build the set of OLD filenames being replaced so we can discard stale episode info.
        # On upgrade events Sonarr populates `deletedFiles` with the file(s) that were replaced.
        # In some Sonarr versions the `episodeFile` field in the Download webhook can transiently
        # point to the old file before the rename completes; filtering against deletedFiles guards
        # against recording the replaced filename in sync history.
        _deleted_filenames: set = set()
        if data.get('isUpgrade'):
            for df in data.get('deletedFiles', []):
                dfn = df.get('relativePath', '').replace('\\', '/').split('/')[-1]
                if dfn:
                    _deleted_filenames.add(dfn)

        ef = data.get('episodeFile', {})
        if ef:
            rp = ef.get('relativePath', '')
            if rp:
                fn = rp.replace('\\', '/').split('/')[-1]
                if fn not in _deleted_filenames:
                    episode_files = [fn]
                    quality = _extract_file_meta(ef)
                    _episode_filename = fn   # single known file — used for rich episode object
                else:
                    log.info("[%s] episodeFile '%s' matches a deletedFile — discarding stale episode info",
                             label, fn)

        if not episode_files:
            efs = data.get('episodeFiles', [])
            if efs:
                _quals = []
                for _f in efs:
                    _fn = _f.get('relativePath', '').replace('\\', '/').split('/')[-1]
                    _q = _extract_file_meta(_f)
                    if _fn:
                        episode_files.append(_fn)
                        _episode_files_meta.append({"f": _fn, "q": _q})
                    if _q and _q not in _quals:
                        _quals.append(_q)
                quality = " / ".join(_quals)

        if not episode_files:
            refs = data.get('renamedEpisodeFiles', [])
            if refs:
                _quals = []
                for _f in refs:
                    _fn = _f.get('relativePath', '').replace('\\', '/').split('/')[-1]
                    _q = _extract_file_meta(_f)
                    if _fn:
                        episode_files.append(_fn)
                        _episode_files_meta.append({"f": _fn, "q": _q})
                    if _q and _q not in _quals:
                        _quals.append(_q)
                quality = " / ".join(_quals)

        # episode placeholder — upgraded to a rich object after custom_formats are resolved below
        if len(episode_files) == 1:
            episode = episode_files[0]
        elif len(episode_files) > 1:
            episode = json.dumps(episode_files)   # fallback; replaced with rich object below if meta available

    # Log raw webhook fields for operator visibility.
    _raw_file = data.get('episodeFile') or data.get('movieFile') or {}
    _raw_qual = _raw_file.get('quality', '<MISSING>')
    _raw_cf   = data.get('customFormats', '<MISSING>')
    log.info("[%s] Raw webhook fields — episodeFile/movieFile.quality=%r  top-level customFormats=%r",
             label, _raw_qual, _raw_cf)

    # Resolve the file ID so we can query the arr API for accurate custom formats.
    # Webhooks sometimes omit customFormats or only include a subset; the
    # /episodefile/{id} and /moviefile/{id} endpoints always return the full
    # evaluated list for that file.
    _file_id = 0
    if data.get('movieFile'):
        _file_id = data['movieFile'].get('id', 0)
    elif data.get('episodeFile'):
        _file_id = data['episodeFile'].get('id', 0)
    elif data.get('episodeFiles'):
        _file_id = data['episodeFiles'][0].get('id', 0)
    elif data.get('renamedEpisodeFiles'):
        _file_id = data['renamedEpisodeFiles'][0].get('id', 0)

    api_cf = _fetch_custom_formats_for_file(instance_type, _file_id)
    if api_cf:
        custom_formats_list = api_cf
    else:
        # Fall back to whatever the webhook included (may be empty or partial)
        for cf in data.get('customFormats', []):
            if isinstance(cf, dict):
                name = cf.get('name', '')
            elif isinstance(cf, str):
                name = cf
            else:
                name = ''
            if name and name not in custom_formats_list:
                custom_formats_list.append(name)

    if quality or custom_formats_list:
        log.info("[%s] Captured quality=%r custom_formats=%r", label, quality, custom_formats_list)

    # Quality profile — not present in the webhook payload; requires an API round-trip.
    item_id = 0
    if 'movie' in data:
        item_id = data['movie'].get('id', 0)
    elif 'series' in data:
        item_id = data['series'].get('id', 0)
    quality_profile = _get_quality_profile_name(instance_type, item_id)

    custom_formats = json.dumps(custom_formats_list) if custom_formats_list else ""

    # Upgrade episode info to rich objects so per-file quality/formats are preserved.
    # Batch events (episodeFiles/renamedEpisodeFiles): each file gets its own quality;
    # custom formats are shared across the batch (all files from the same release).
    # Single-file events: straightforward one-item rich list.
    if _episode_files_meta and (quality or custom_formats_list):
        episode = json.dumps([
            {"f": m["f"], "q": m["q"], "cf": custom_formats_list}
            for m in _episode_files_meta
        ])
    elif _episode_filename and (quality or custom_formats_list):
        episode = json.dumps([{"f": _episode_filename, "q": quality, "cf": custom_formats_list}])

    result, status = enqueue_sync(raw_path, label, episode=episode,
                                  quality=quality, custom_formats=custom_formats,
                                  quality_profile=quality_profile)
    return jsonify(result), status


# ---------------------------------------------------------------------------
# Demo mode — fake data for screenshots / public demos
# ---------------------------------------------------------------------------

_DEMO_INVITES = [
    {
        "id": 1, "token": "demoABC123", "label": "Friends & Family",
        "section_ids": '["1","2"]', "section_names": ["TV Shows", "Movies"],
        "allow_sync": 0, "allow_channels": 1, "home_user": 0,
        "duration_days": 0, "max_uses": 10, "uses": 3,
        "created_at": 1736000000, "link_expires_at": None, "status": "active",
        "link_expired": False, "max_reached": False, "is_active": True,
        "grants": [
            {"id": 1, "invite_id": 1, "plex_username": "alice", "accepted_at": 1736100000, "access_expires_at": None, "revoked": 0},
            {"id": 2, "invite_id": 1, "plex_username": "bob",   "accepted_at": 1736200000, "access_expires_at": None, "revoked": 0},
            {"id": 3, "invite_id": 1, "plex_username": "charlie","accepted_at": 1736300000,"access_expires_at": None, "revoked": 0},
        ],
    },
    {
        "id": 2, "token": "demoXYZ789", "label": "30-day trial",
        "section_ids": '["2"]', "section_names": ["Movies"],
        "allow_sync": 0, "allow_channels": 0, "home_user": 0,
        "duration_days": 30, "max_uses": 1, "uses": 1,
        "created_at": 1735000000, "link_expires_at": 1738000000, "status": "active",
        "link_expired": True, "max_reached": True, "is_active": False,
        "grants": [
            {"id": 4, "invite_id": 2, "plex_username": "diana", "accepted_at": 1735100000, "access_expires_at": 1737700000, "revoked": 0},
        ],
    },
]

_DEMO_SESSIONS = [
    {
        "user": "john", "title": "Ozymandias", "show": "Breaking Bad",
        "episode": "S05 · E14", "type": "episode", "player": "Plex for Apple TV",
        "state": "playing", "progress_pct": 42,
        "duration_str": "47:12", "position_str": "19:50",
        "quality": "1080p", "stream_type": "Direct Play", "transcode": False,
        "player_address": "192.168.1.42", "player_remote_address": "104.18.22.55",
        "thumb_key": "/demo/breaking-bad",
    },
    {
        "user": "sarah", "title": "Dune: Part Two", "show": None,
        "episode": None, "type": "movie", "player": "Plex Web",
        "state": "playing", "progress_pct": 68,
        "duration_str": "2:46:00", "position_str": "1:52:53",
        "quality": "4K", "stream_type": "Direct Stream", "transcode": False,
        "player_address": "192.168.1.77", "player_remote_address": "81.2.69.142",
        "thumb_key": "/demo/dune-part-two",
    },
    {
        "user": "mike", "title": "Napkins", "show": "The Bear",
        "episode": "S03 · E01", "type": "episode", "player": "Plex for Android",
        "state": "paused", "progress_pct": 15,
        "duration_str": "39:04", "position_str": "5:51",
        "quality": "720p", "stream_type": "Transcode", "transcode": True,
        "player_address": "192.168.1.15", "player_remote_address": "203.0.113.42",
        "thumb_key": "/demo/the-bear",
    },
]

# TMDB poster paths for demo sessions (w185 size)
_DEMO_POSTERS: dict[str, str] = {
    "/demo/breaking-bad":  "https://image.tmdb.org/t/p/w185/ggFHVNu6YYI5L9pCfOacjizRGt.jpg",
    "/demo/dune-part-two": "https://image.tmdb.org/t/p/w185/1pdfLvkbY9ohJlCjQH2CZjjYVvJ.jpg",
    "/demo/the-bear":      "https://image.tmdb.org/t/p/w185/sHFlbKS3WLqMnp9t2ghADIJFnuQ.jpg",
}

# Fake geo data keyed by demo remote IP — returned directly to avoid hitting ipinfo.io
_DEMO_GEO: dict[str, dict] = {
    "104.18.22.55": {"status": "success", "query": "104.18.22.55", "city": "New York", "regionName": "New York", "country": "United States", "countryCode": "US", "lat": 40.7128, "lon": -74.0060},
    "81.2.69.142":  {"status": "success", "query": "81.2.69.142",  "city": "London",   "regionName": "England",  "country": "United Kingdom", "countryCode": "GB", "lat": 51.5074, "lon": -0.1278},
    "203.0.113.42": {"status": "success", "query": "203.0.113.42", "city": "Sydney",   "regionName": "New South Wales", "country": "Australia", "countryCode": "AU", "lat": -33.8688, "lon": 151.2093},
}


def _demo_history() -> list:
    """Return fake sync history entries for demo/screenshot mode."""
    from datetime import timedelta
    now = now_local()
    raw = [
        {
            "ts": (now - timedelta(minutes=3)).strftime("%Y-%m-%dT%H:%M:%S"),
            "label": "SONARR", "status": "ok", "error": "", "duration_s": 3.2,
            "path": "/media/tv/Breaking Bad (2008)/Season 5/",
            "episode": "Breaking.Bad.S05E14.Ozymandias.1080p.BluRay.mkv",
            "quality": "Bluray-1080p", "custom_formats": '["HDR", "DV"]',
            "quality_profile": "HD-1080p Remux",
        },
        {
            "ts": (now - timedelta(minutes=18)).strftime("%Y-%m-%dT%H:%M:%S"),
            "label": "SONARR", "status": "ok", "error": "", "duration_s": 4.1,
            "path": "/media/tv/The Bear (2022)/Season 3/",
            "episode": '[{"f":"The.Bear.S03E01.Napkins.1080p.WEB-DL.mkv","q":"WEB-DL-1080p","cf":["HLG","ATMOS"]},{"f":"The.Bear.S03E02.Bolognese.1080p.WEB-DL.mkv","q":"WEB-DL-1080p","cf":["HLG"]},{"f":"The.Bear.S03E03.Doors.And.Windows.720p.WEB-DL.mkv","q":"WEB-DL-720p","cf":[]}]',
            "quality": "WEB-DL-1080p", "custom_formats": '["HLG"]',
            "quality_profile": "WEB-1080p",
        },
        {
            "ts": (now - timedelta(hours=1, minutes=5)).strftime("%Y-%m-%dT%H:%M:%S"),
            "label": "RADARR", "status": "ok", "error": "", "duration_s": 5.7,
            "path": "/media/movies/Dune Part Two (2024)/",
            "episode": "Dune.Part.Two.2024.2160p.BluRay.REMUX.HEVC.DV.HDR10Plus.TrueHD.Atmos.7.1.mkv",
            "quality": "Bluray-2160p",
            "custom_formats": '["HDR10+", "DV", "Remux"]',
            "quality_profile": "UHD Remux",
        },
        {
            "ts": (now - timedelta(hours=2, minutes=32)).strftime("%Y-%m-%dT%H:%M:%S"),
            "label": "SONARR", "status": "ok", "error": "", "duration_s": 2.8,
            "path": "/media/tv/Severance (2022)/Season 2/",
            "episode": "Severance.S02E04.Woes.Hollow.1080p.ATVP.WEB-DL.mkv",
            "quality": "WEB-DL-1080p", "custom_formats": '["ATMOS"]',
            "quality_profile": "WEB-1080p",
        },
        {
            "ts": (now - timedelta(hours=4, minutes=17)).strftime("%Y-%m-%dT%H:%M:%S"),
            "label": "RADARR", "status": "error",
            "error": "ReadTimeout: Plex did not respond within 60s",
            "duration_s": 60.0,
            "path": "/media/movies/Avatar The Way of Water (2022)/",
            "episode": "", "quality": "Bluray-2160p",
            "custom_formats": '["HDR10", "DV"]', "quality_profile": "UHD Remux",
        },
        {
            "ts": (now - timedelta(hours=6, minutes=44)).strftime("%Y-%m-%dT%H:%M:%S"),
            "label": "SONARR", "status": "ok", "error": "", "duration_s": 3.5,
            "path": "/media/tv/Shogun (2024)/Season 1/",
            "episode": "Shogun.S01E05.Crimson.Sky.1080p.DSNP.WEB-DL.mkv",
            "quality": "WEB-DL-1080p", "custom_formats": '[]',
            "quality_profile": "WEB-1080p",
        },
        {
            "ts": (now - timedelta(hours=9, minutes=11)).strftime("%Y-%m-%dT%H:%M:%S"),
            "label": "RADARR", "status": "ok", "error": "", "duration_s": 4.3,
            "path": "/media/movies/Oppenheimer (2023)/",
            "episode": "Oppenheimer.2023.1080p.BluRay.REMUX.AVC.TrueHD.Atmos.7.1.mkv",
            "quality": "Bluray-1080p",
            "custom_formats": '["ATMOS", "TrueHD"]', "quality_profile": "HD-1080p Remux",
        },
        {
            "ts": (now - timedelta(hours=11, minutes=58)).strftime("%Y-%m-%dT%H:%M:%S"),
            "label": "MANUAL", "status": "ok", "error": "", "duration_s": 2.1,
            "path": "/media/tv/The Last of Us (2023)/Season 1/",
            "episode": "The.Last.of.Us.S01E01.When.Youre.Lost.in.the.Darkness.1080p.WEB-DL.mkv",
            "quality": "WEB-DL-1080p", "custom_formats": '[]', "quality_profile": "",
        },
    ]
    for n, item in enumerate(raw, 1):
        item['id'] = n
        display, ep_list, ep_rich = _parse_episode_field(item.get('episode', ''))
        item['episode_display'] = display
        item['episode_list'] = ep_list
        item['episode_rich'] = ep_rich
        cf_raw = item.get('custom_formats', '') or ''
        try:
            item['custom_format_list'] = json.loads(cf_raw) if cf_raw else []
        except (json.JSONDecodeError, ValueError):
            item['custom_format_list'] = []
    return raw


# ---------------------------------------------------------------------------
# Routes
# ---------------------------------------------------------------------------

@app.route('/webhook/sonarr', methods=['POST'])
@csrf.exempt
def webhook_sonarr():
    return process_webhook(request.get_json(silent=True) or {}, "sonarr")


@app.route('/webhook/radarr', methods=['POST'])
@csrf.exempt
def webhook_radarr():
    return process_webhook(request.get_json(silent=True) or {}, "radarr")


@app.route('/login/demo')
def login_demo():
    if not DEMO_MODE:
        return redirect(url_for('login'))
    session.permanent = False
    session['authenticated'] = True
    session['demo'] = True
    return redirect(url_for('manual_webhook'))


def _onboarding_needed() -> bool:
    """True when this instance has never been connected to Plex — used to
    show a first-run setup wizard instead of a bare login form."""
    return not PLEX_TOKEN


@app.route('/onboarding', methods=['GET', 'POST'])
def onboarding():
    """First-run setup wizard: set an admin password and connect Plex,
    shown instead of the login page until a Plex token is configured."""
    if PLEX_TOKEN:
        return redirect(url_for('login'))

    message = ""
    msg_class = "info"
    if request.method == 'POST':
        step = request.form.get('step', '')
        if step == 'password':
            new_pass = request.form.get('new_password', '')
            if not _cfg_is_env('MANUAL_PASS') and new_pass.strip():
                settings_store.set('MANUAL_PASS', hash_admin_password(new_pass))
                load_config()
            return redirect(url_for('onboarding'))
        elif step == 'plex_manual':
            url = request.form.get('plex_url', '').strip()
            token = request.form.get('plex_token', '').strip()
            if not token:
                message = "Plex token is required"
                msg_class = "error"
            else:
                if not _cfg_is_env('PLEX_URL') and url:
                    settings_store.set('PLEX_URL', url)
                if not _cfg_is_env('PLEX_TOKEN'):
                    settings_store.set('PLEX_TOKEN', token)
                load_config()
                invalidate_plex()
                return redirect(url_for('login'))

    return render_template(
        'onboarding.html', message=message, msg_class=msg_class,
        manual_pass_locked=_cfg_is_env('MANUAL_PASS'),
        using_default_pass=check_admin_password("password"),
    )


@app.route('/login', methods=['GET', 'POST'])
def login():
    if request.method == 'GET' and _onboarding_needed():
        return redirect(url_for('onboarding'))
    error = ""
    if request.method == 'POST':
        username = request.form.get('username', '').strip()
        password = request.form.get('password', '')
        # Constant-time comparison so response timing can't be used to probe
        # the configured username/password character by character.
        user_ok = text_equal(username, MANUAL_USER)
        pass_ok = check_admin_password(password)
        if user_ok and pass_ok:
            session.permanent = bool(request.form.get('remember_me'))
            session['authenticated'] = True
            return redirect(safe_next_url(request.form.get('next', '')))
        error = "Invalid username or password."
    return render_template('login.html', error=error,
                           next_url=request.args.get('next', ''))


def _create_plex_pin():
    """Create a Plex.tv PIN. Returns ((id, auth_url), None) or (None, error_response)."""
    try:
        r = requests.post(
            "https://plex.tv/api/v2/pins", params={"strong": "true"},
            headers={
                "X-Plex-Client-Identifier": PLEX_IDENTIFIER,
                "X-Plex-Product": PLEX_IDENTIFIER,
                "Accept": "application/json",
            }, timeout=15,
        )
        r.raise_for_status()
        data = r.json()
    except requests.RequestException as exc:
        log.error("[AUTH] Failed to create Plex PIN: %s", exc)
        return None, (jsonify({"error": "Could not reach plex.tv"}), 502)

    pin_id, pin_code = data.get("id"), data.get("code")
    if not pin_id or not pin_code:
        log.error("[AUTH] Unexpected plex.tv PIN response: %r", data)
        return None, (jsonify({"error": "Unexpected response from plex.tv"}), 502)

    auth_url = (
        "https://app.plex.tv/auth#?"
        + urllib.parse.urlencode({
            "clientID": PLEX_IDENTIFIER,
            "code": pin_code,
            "context[device][product]": PLEX_IDENTIFIER,
        })
    )
    return (pin_id, auth_url), None


@app.route('/auth/plex/start', methods=['POST'])
@csrf.exempt
def auth_plex_start():
    """Create a Plex.tv PIN and return the auth URL for the login popup."""
    pin, error = _create_plex_pin()
    if error:
        return error
    pin_id, auth_url = pin
    # Bind the PIN to this browser session. The poll endpoints will only look
    # up a PIN this same session created, so a caller can't walk plex.tv PIN
    # ids hunting for one someone else has already claimed.
    session['plex_pin_id'] = str(pin_id)
    return jsonify({"id": pin_id, "auth_url": auth_url})


def _session_pin_id(pin_id: str) -> bool:
    """True when `pin_id` is the PIN this browser session created."""
    expected = str(session.get('plex_pin_id', ''))
    return bool(expected) and _secrets.compare_digest(str(pin_id), expected)


def _poll_plex_pin(pin_id: str):
    """Poll a Plex.tv PIN. Returns (token_or_None, error_response_or_None)."""
    try:
        r = requests.get(
            f"https://plex.tv/api/v2/pins/{pin_id}",
            headers={
                "X-Plex-Client-Identifier": PLEX_IDENTIFIER,
                "Accept": "application/json",
            }, timeout=15,
        )
        r.raise_for_status()
        data = r.json()
    except requests.RequestException as exc:
        log.error("[AUTH] Failed to poll Plex PIN: %s", exc)
        return None, (jsonify({"error": "Could not reach plex.tv"}), 502)
    return data.get("authToken"), None


@app.route('/auth/plex/poll', methods=['GET'])
def auth_plex_poll():
    """Poll a Plex.tv PIN for completion; log the session in once claimed."""
    pin_id = request.args.get('id', '').strip()
    if not pin_id:
        return jsonify({"error": "id required"}), 400
    if not _session_pin_id(pin_id):
        return jsonify({"error": "unknown sign-in request"}), 403
    new_token, error = _poll_plex_pin(pin_id)
    if error:
        return error
    if not new_token:
        return jsonify({"authenticated": False})
    session.pop('plex_pin_id', None)   # single use

    # If a Plex account is already configured, only allow that same account
    # to sign in — otherwise any Plex user could log into the admin panel.
    existing_token = PLEX_TOKEN
    if existing_token:
        try:
            new_account = MyPlexAccount(token=new_token)
            existing_account = MyPlexAccount(token=existing_token)
            if new_account.uuid != existing_account.uuid:
                log.warning("[AUTH] Plex login from a different account was rejected")
                return jsonify({"error": "This Plex account doesn't match the configured server owner"}), 403
        except Exception as exc:
            log.error("[AUTH] Failed to verify Plex account: %s", exc)
            return jsonify({"error": "Could not verify Plex account"}), 502
    elif not _cfg_is_env("PLEX_TOKEN"):
        # No account configured yet — bootstrap PLEX_TOKEN from this login.
        settings_store.set("PLEX_TOKEN", new_token)
        load_config()
        invalidate_plex()
        log.info("[AUTH] PLEX_TOKEN set from Plex sign-in")

    session.permanent = True
    session['authenticated'] = True
    return jsonify({"authenticated": True})


@app.route('/api/plex/token/poll', methods=['GET'])
@requires_auth
def api_plex_token_poll():
    """Poll a Plex.tv PIN and return the raw token once claimed, for the
    Settings page's 'Get Token via Plex Sign-In' button. The caller is
    already an authenticated admin, so no account-matching is enforced —
    the point of this button is to let them pick whichever account they want."""
    pin_id = request.args.get('id', '').strip()
    if not pin_id:
        return jsonify({"error": "id required"}), 400
    if not _session_pin_id(pin_id):
        return jsonify({"error": "unknown sign-in request"}), 403
    token, error = _poll_plex_pin(pin_id)
    if error:
        return error
    if not token:
        return jsonify({"token": None})
    session.pop('plex_pin_id', None)   # single use
    return jsonify({"token": token})


@app.route('/logout')
def logout():
    session.clear()
    return redirect(url_for('login'))


@app.route('/', methods=['GET', 'POST'])
@requires_auth
def manual_webhook():
    message = ""
    msg_class = "info"

    if request.method == 'POST':
        raw_path = request.form.get('path', '').strip()
        if raw_path:
            result, _ = enqueue_sync(raw_path, "MANUAL")
            status = result.get("status")
            if status == "queued":
                message = f"✓ Sync queued for: {result.get('path', raw_path)}"
                msg_class = "success"
            elif status == "deduplicated":
                message = f"⚠ Already in queue: {raw_path}"
                msg_class = "warn"
            elif status == "deferred":
                message = f"⚠ Recently synced, scan deferred until cooldown expires: {raw_path}"
                msg_class = "warn"
            else:
                message = f"✗ {result.get('reason', 'Unknown error')} for: {raw_path}"
                msg_class = "error"
        else:
            message = "✗ No path provided."
            msg_class = "error"

    # Filters
    search_q = request.args.get('q', '').strip()
    status_filter = request.args.get('status', '').strip()
    quality_filter = request.args.get('quality', '').strip()
    profile_filter = request.args.get('profile', '').strip()
    if status_filter not in ('ok', 'error', ''):
        status_filter = ''

    # Pagination
    page = safe_int(request.args.get('page', 1), 1, minimum=1)
    per_page = 25
    offset = (page - 1) * per_page

    if session.get('demo'):
        recent = _demo_history()
        total_count = len(recent)
        total_pages = 1
    else:
        recent = history.get_recent(limit=per_page, offset=offset, search=search_q,
                                    status_filter=status_filter, quality_filter=quality_filter,
                                    profile_filter=profile_filter)
        total_count = history.count(search=search_q, status_filter=status_filter,
                                    quality_filter=quality_filter, profile_filter=profile_filter)
        total_pages = (total_count + per_page - 1) // per_page

    with _in_flight_lock:
        retrying = {t.retry_of for t in _in_flight.values() if t.retry_of}
    auto_pending = {} if session.get('demo') else _auto_retry_pending()
    for item in recent:
        item['retrying'] = (item.get('retry_of') or item.get('id')) in retrying
        item['auto_retry_label'] = _auto_retry_label(auto_pending.get(item.get('id')))
        display, ep_list, ep_rich = _parse_episode_field(item.get('episode', ''))
        item['episode_display'] = display
        item['episode_list'] = ep_list
        item['episode_rich'] = ep_rich
        cf_raw = item.get('custom_formats', '') or ''
        try:
            item['custom_format_list'] = json.loads(cf_raw) if cf_raw else []
        except (json.JSONDecodeError, ValueError):
            item['custom_format_list'] = []

    def _qs(**kw):
        return urllib.parse.urlencode([(k, v) for k, v in kw.items() if v])

    # search_qs: preserves q + quality + profile (used by status pills)
    search_qs    = _qs(q=search_q, quality=quality_filter, profile=profile_filter)
    # filter_qs: all active filters (used by pagination)
    filter_qs    = _qs(q=search_q, status=status_filter, quality=quality_filter, profile=profile_filter)
    # no_quality_qs: all filters except quality (used by quality tag links + clear quality pill)
    no_quality_qs = _qs(q=search_q, status=status_filter, profile=profile_filter)
    # no_profile_qs: all filters except profile (used by profile tag links + clear profile pill)
    no_profile_qs = _qs(q=search_q, status=status_filter, quality=quality_filter)

    return render_template(
        'manual_ui.html',
        message=message,
        msg_class=msg_class,
        history=recent,
        page=page,
        total_pages=total_pages,
        total_count=total_count,
        retention_days=HISTORY_DAYS,
        search_q=search_q,
        status_filter=status_filter,
        quality_filter=quality_filter,
        profile_filter=profile_filter,
        search_qs=search_qs,
        filter_qs=filter_qs,
        no_quality_qs=no_quality_qs,
        no_profile_qs=no_profile_qs,
        plex_url=PLEX_URL,
        demo=session.get('demo', False),
    )


@app.route('/api/history/<int:entry_id>/retry', methods=['POST'])
@requires_auth
def api_retry_sync(entry_id):
    """Queue a failed sync again, with the same path and episode details.

    CSRF-protected like a form post: the Sync tab sends the token in an
    X-CSRFToken header.
    """
    if session.get('demo'):
        return jsonify({"status": "demo", "message": "Retry is disabled in demo mode"}), 200
    entry = history.get(entry_id)
    if not entry:
        return jsonify({"status": "error",
                        "message": "That sync is no longer in the history"}), 404
    if entry["status"] != "error":
        return jsonify({"status": "error", "message": "Only failed syncs can be retried"}), 400
    if entry["retry_status"] is not None:
        # The button is gone once a retry is recorded; a stale page can still send it.
        return jsonify({"status": "error",
                        "message": "Already retried — the result is further up the history"}), 409
    status, message, code = _queue_retry(entry)
    return jsonify({"status": status, "message": message}), code


def _auto_retry_label(pending) -> str:
    """'auto-retry at 14:05 (1/3)' for a row the scheduler will retry, else ''."""
    if not pending:
        return ""
    due_at, attempt = pending
    due = datetime.fromtimestamp(due_at, LOCAL_TZ)
    when = (f"at {due.strftime('%H:%M')}" if due.date() == now_local().date()
            else f"on {due.strftime('%b %d %H:%M')}")
    if due_at <= time.time():
        when = "due now"
    return f"auto-retry {when} ({attempt}/{AUTO_RETRY_ATTEMPTS})"


def _queue_retry(entry: dict, auto: bool = False) -> tuple:
    """Queue a failed history row again; the Retry button and auto_retry_scheduler().

    Returns (status, message, http_status). status is 'queued' when a scan was
    queued and 'deduplicated' when the folder already was.
    """
    # Retries of a retry point at the original failure, so it shows the outcome.
    root = entry.get("retry_of") or entry["id"]

    raw_path = entry.get("raw_path") or ""
    if not raw_path and USE_RCLONE:
        # Older rows only kept the mapped folder, and the rclone path can only
        # be derived from the original one.
        return ("error", "This failure was recorded before retries were possible, and rclone "
                         "needs its original path — queue it from Trigger path scan instead", 409)

    result, _ = enqueue_sync(raw_path or entry["path"], entry["label"],
                             episode=entry.get("episode") or "",
                             quality=entry.get("quality") or "",
                             custom_formats=entry.get("custom_formats") or "",
                             quality_profile=entry.get("quality_profile") or "",
                             retry_of=root, premapped=not raw_path, auto_retry=auto)
    status = result.get("status")
    if status == "queued":
        log.info("[%s] [%s] Queued retry of failed sync #%d: %s", entry["label"],
                 "AUTO-RETRY" if auto else "RETRY", entry["id"], entry["path"])
        return status, "Retry queued", 200
    if status == "deduplicated":
        return status, "This folder is already queued", 200
    return status or "error", f"Can't retry: {result.get('reason', 'unknown error')}", 409


@app.route('/api/server-stats', methods=['GET'])
@requires_auth
def api_server_stats():
    """Return Plex server CPU, RAM, and bandwidth stats."""
    if session.get('demo'):
        import math
        t = time.time()
        # Produce smoothly varying fake values using sine waves so each poll looks different
        host_cpu  = round(18 + 12 * math.sin(t / 13) + 5 * math.sin(t / 7), 1)
        plex_cpu  = round(8  +  6 * math.sin(t / 17) + 3 * math.sin(t / 5), 1)
        host_ram  = round(54 +  8 * math.sin(t / 23) + 4 * math.sin(t / 11), 1)
        plex_ram  = round(22 +  5 * math.sin(t / 19) + 2 * math.sin(t / 9),  1)
        lan_bytes = int((820 + 180 * math.sin(t / 11)) * 1024 * 1024)
        wan_bytes = int((340 +  90 * math.sin(t / 7))  * 1024 * 1024)
        return jsonify({
            "resources": {
                "host_cpu_pct":     host_cpu,
                "process_cpu_pct":  plex_cpu,
                "host_ram_pct":     host_ram,
                "process_ram_pct":  plex_ram,
                "at": int(t),
            },
            "bandwidth": {
                "lan_bytes":   lan_bytes,
                "wan_bytes":   wan_bytes,
                "total_bytes": lan_bytes + wan_bytes,
            },
        })
    plex = get_plex()
    if plex is None:
        return jsonify({"error": "Plex unavailable"}), 503

    _plex_headers = {"Accept": "application/json", "X-Plex-Token": PLEX_TOKEN}
    result = {"resources": None, "bandwidth": None}
    try:
        r = requests.get(
            f"{PLEX_URL}/statistics/resources",
            headers=_plex_headers,
            params={"timespan": 6},
            timeout=5,
        )
        if r.ok:
            mc = r.json().get("MediaContainer", {})
            # Plex nests StatisticsResources under a Device list
            items = mc.get("StatisticsResources", [])
            if not items:
                for dev in mc.get("Device", []):
                    items.extend(dev.get("StatisticsResources", []))
            log.debug("/statistics/resources returned %d items; keys=%s", len(items), list(mc.keys()))
            if items:
                latest = items[-1]
                result["resources"] = {
                    "host_cpu_pct":     round(float(latest.get("hostCpuUtilization", 0)), 1),
                    "process_cpu_pct":  round(float(latest.get("processCpuUtilization", 0)), 1),
                    "host_ram_pct":     round(float(latest.get("hostMemoryUtilization", 0)), 1),
                    "process_ram_pct":  round(float(latest.get("processMemoryUtilization", 0)), 1),
                    "at":               latest.get("timespan", 0),
                }
        else:
            log.debug("/statistics/resources HTTP %s: %s", r.status_code, r.text[:200])
    except Exception as exc:
        log.warning("Failed to fetch /statistics/resources: %s", exc)

    try:
        r = requests.get(
            f"{PLEX_URL}/statistics/bandwidth",
            headers=_plex_headers,
            params={"timespan": 6},
            timeout=5,
        )
        if r.ok:
            items = r.json().get("MediaContainer", {}).get("StatisticsBandwidth", [])
            lan_bytes = sum(int(i.get("bytes", 0)) for i in items if i.get("lan") is True)
            wan_bytes = sum(int(i.get("bytes", 0)) for i in items if i.get("lan") is False)
            total_bytes = lan_bytes + wan_bytes
            result["bandwidth"] = {
                "lan_bytes": lan_bytes,
                "wan_bytes": wan_bytes,
                "total_bytes": total_bytes,
            }
    except Exception as exc:
        log.debug("Failed to fetch /statistics/bandwidth: %s", exc)

    return jsonify(result)


@app.route('/health', methods=['GET'])
def health():
    plex_ok = get_plex() is not None
    return jsonify({
        "status": "ok" if plex_ok else "degraded",
        "plex_connected": plex_ok,
        "rclone_enabled": USE_RCLONE,
        "queue_depth": sync_queue.qsize(),
        "worker_alive": _worker_alive.is_set(),
    }), 200 if plex_ok else 207


_plex_update_cache: dict = {"ts": 0, "data": None}
_PLEX_UPDATE_TTL = 3600  # 1 hour


@app.route('/api/plex-update', methods=['GET'])
@requires_auth
def api_plex_update():
    """Check whether a Plex Media Server update is available (cached 1 h)."""
    now = time.time()
    if now - _plex_update_cache["ts"] < _PLEX_UPDATE_TTL and _plex_update_cache["data"] is not None:
        return jsonify(_plex_update_cache["data"])

    plex = get_plex()
    if plex is None:
        return jsonify({"available": False, "error": "plex_unavailable"}), 503

    try:
        releases = plex.query("/updater/status")
        # The /updater/status response is an XML MediaContainer; PlexAPI parses
        # it into an ElementTree element. The update info lives in <Release> children.
        available = False
        version = ""
        release_notes_url = ""
        if releases is not None:
            for rel in releases:
                if rel.tag == "Release":
                    available = True
                    version = rel.attrib.get("version", "")
                    release_notes_url = rel.attrib.get("fixed", "")
                    break
        data = {"available": available, "version": version, "release_notes_url": release_notes_url}
    except Exception as exc:
        log.debug("Plex update check failed: %s", exc)
        data = {"available": False}

    _plex_update_cache["ts"] = now
    _plex_update_cache["data"] = data
    return jsonify(data)


def _stats_payload(stats: Optional[dict] = None) -> dict:
    """Aggregate sync and queue stats: /api/stats and the Stats tab."""
    stats = stats or history.get_stats()
    last  = stats["last_sync"]
    with _in_flight_lock:
        in_flight_count = len(_in_flight)
        deferred_count = len(_cooldown_pending)
    return {
        "syncs": {
            "total":          stats["total"],
            "ok":             stats["successful"],
            "failed":         stats["failed"],
            "sonarr":         stats["sonarr"],
            "radarr":         stats["radarr"],
            "manual":         stats["manual"],
            "avg_duration_s": stats["avg_duration_s"],
        },
        "queue": {
            "depth":     sync_queue.qsize(),
            "in_flight": in_flight_count,
            "deferred":  deferred_count,
        },
        "worker": {
            "alive": _worker_alive.is_set(),
        },
        "last_sync": {
            "at":     last["ts"]     if last else None,
            "status": last["status"] if last else None,
            "label":  last["label"]  if last else None,
            "path":   last["path"]   if last else None,
        },
        "retention_days": HISTORY_DAYS,
    }


def _demo_stats_payload() -> dict:
    """The Stats tab in demo mode, counted from the same fake history the
    Sync tab shows. The queue is empty: demo mode never queues anything."""
    rows = _demo_history()
    durations = [r.get("duration_s") or 0 for r in rows]
    last = rows[0] if rows else None
    payload = _stats_payload({
        "total":      len(rows),
        "successful": sum(r["status"] == "ok" for r in rows),
        "failed":     sum(r["status"] == "error" for r in rows),
        "sonarr":     sum(r["label"] == "SONARR" for r in rows),
        "radarr":     sum(r["label"] == "RADARR" for r in rows),
        "manual":     sum(r["label"] == "MANUAL" for r in rows),
        "avg_duration_s": round(sum(durations) / len(durations), 2) if durations else 0.0,
        "last_sync": last and {k: last[k] for k in ("ts", "status", "label", "path")},
    })
    payload["queue"] = {"depth": 0, "in_flight": 0, "deferred": 0}
    payload["worker"] = {"alive": True}
    return payload


@app.route('/api/stats', methods=['GET'])
def api_stats():
    """Aggregate stats endpoint — designed for Homepage customapi widget.

    Example Homepage widget config:
        widget:
          type: customapi
          url: http://<host>:5000/api/stats
          refreshInterval: 30000
          mappings:
            - field: syncs.total    label: Total    format: number
            - field: syncs.ok       label: Success  format: number
            - field: syncs.failed   label: Failed   format: number
            - field: queue.depth    label: Queued   format: number
    """
    return jsonify(_stats_payload())


@app.route('/stats', methods=['GET'])
@requires_auth
def stats_page():
    """Stats tab: the sync totals and queue the companion app's Server tab shows."""
    demo = bool(session.get('demo'))
    return render_template('stats.html', stats=_demo_stats_payload() if demo else _stats_payload(), demo=demo)



# ---------------------------------------------------------------------------
# Sessions / Now Playing API
# ---------------------------------------------------------------------------

@app.route('/api/sessions', methods=['GET'])
@requires_auth
def api_sessions():
    """Return current Plex sessions for the Now Playing dashboard."""
    if session.get('demo'):
        demo_result = []
        for s in _DEMO_SESSIONS:
            demo_result.append({
                'session_id': f"demo-{s['user']}",
                'rating_key': '', 'plex_item_key': '', 'type': s['type'],
                'title': s['title'], 'year': None,
                'show_title': s.get('show'), 'season_episode': s.get('episode'),
                'thumb_key': s.get('thumb_key'),
                'progress_pct': s['progress_pct'],
                'view_offset_ms': 0, 'duration_ms': 0,
                'state': s['state'], 'stream_type': s['stream_type'],
                'video_resolution': s['quality'].replace('p','') if s['quality'].endswith('p') else s['quality'],
                'bitrate_kbps': None,
                'user': s['user'],
                'player_device': s['player'], 'player_platform': '', 'player_product': '',
                'player_address': s.get('player_address', ''), 'player_remote_address': s.get('player_remote_address', ''),
            })
        return jsonify({'sessions': demo_result, 'machine_id': ''})
    plex_instance = get_plex()
    if not plex_instance:
        return jsonify({"error": "Plex not connected", "sessions": []}), 503
    try:
        sessions_data = plex_instance.sessions()
        result = []
        machine_id = getattr(plex_instance, 'machineIdentifier', '')
        for s in sessions_data:
            players = getattr(s, 'players', [])
            player = players[0] if players else None
            transcode_sessions = getattr(s, 'transcodeSessions', [])
            ts = transcode_sessions[0] if transcode_sessions else None

            media_type = getattr(s, 'type', 'unknown')

            season_ep = None
            if media_type == 'episode':
                season = getattr(s, 'parentIndex', None)
                episode = getattr(s, 'index', None)
                if season and episode:
                    season_ep = f"S{int(season):02d}E{int(episode):02d}"

            # Prefer show poster for episodes
            if media_type == 'episode':
                thumb_key = getattr(s, 'grandparentThumb', None) or getattr(s, 'thumb', None)
            else:
                thumb_key = getattr(s, 'thumb', None)

            view_offset = getattr(s, 'viewOffset', 0) or 0
            duration = getattr(s, 'duration', 0) or 0
            progress_pct = round((view_offset / duration * 100), 1) if duration > 0 else 0

            if ts:
                vd = getattr(ts, 'videoDecision', 'directplay')
                ad = getattr(ts, 'audioDecision', 'directplay')
                hw = vd == 'transcode' and (getattr(ts, 'transcodeHwEncoding', False) or getattr(ts, 'transcodeHwRequested', False))
                _DEC = {'directplay': 'Direct Play', 'copy': 'Direct Stream', 'transcode': 'Transcode'}
                video_label = 'HW Transcode' if hw else _DEC.get(vd, vd.title() if vd else 'Direct Play')
                audio_label = _DEC.get(ad, ad.title() if ad else 'Direct Play')
                stream_type = video_label if video_label == audio_label else f"{video_label} · Audio {audio_label}"
            else:
                stream_type = 'Direct Play'

            media_parts = getattr(s, 'media', [])
            video_resolution = None
            bitrate = None
            if media_parts:
                video_resolution = getattr(media_parts[0], 'videoResolution', None)
                bitrate = getattr(media_parts[0], 'bitrate', None)

            usernames = getattr(s, 'usernames', [])
            username = usernames[0] if usernames else getattr(s, 'username', 'Unknown')

            player_address = getattr(player, 'address', '') or '' if player else ''
            # PlexAPI's PlexClient._loadData doesn't map remotePublicAddress, so
            # getattr() always returns ''. Fall back to reading the raw XML attrib.
            _raw_remote = (
                getattr(player, 'remotePublicAddress', None)
                or (player._data.attrib.get('remotePublicAddress') if player and hasattr(player, '_data') else None)
                or ''
            )
            player_remote = _raw_remote if player else ''

            result.append({
                'session_id':       str(getattr(s, 'sessionKey', id(s))),
                'rating_key':       str(getattr(s, 'ratingKey', '')),
                'plex_item_key':    getattr(s, 'key', ''),
                'type':             media_type,
                'title':            getattr(s, 'title', ''),
                'year':             getattr(s, 'year', None),
                'show_title':       getattr(s, 'grandparentTitle', None),
                'season_episode':   season_ep,
                'thumb_key':        thumb_key,
                'progress_pct':     progress_pct,
                'view_offset_ms':   view_offset,
                'duration_ms':      duration,
                'state':            (getattr(player, 'state', None)
                                    or (player._data.attrib.get('state') if player and hasattr(player, '_data') else None)
                                    or 'unknown'),
                'stream_type':      stream_type,
                'video_resolution': video_resolution,
                'bitrate_kbps':     bitrate,
                'user':             username,
                'player_device':    getattr(player, 'title', getattr(player, 'device', '')) if player else '',
                'player_platform':  getattr(player, 'platform', '') if player else '',
                'player_product':   getattr(player, 'product', '') if player else '',
                'player_address':   player_address,
                'player_remote_address': player_remote,
            })
        return jsonify({'sessions': result, 'machine_id': machine_id})
    except Exception as exc:
        log.error("Error fetching sessions: %s", exc)
        return jsonify({'error': 'Failed to retrieve sessions.', 'sessions': []}), 500


@app.route('/api/thumb')
@requires_auth
def api_thumb():
    """Proxy Plex thumbnails so the token never appears in the browser."""
    key = request.args.get('key', '').strip()
    if not key:
        return '', 404
    if session.get('demo') and key in _DEMO_POSTERS:
        try:
            r = requests.get(_DEMO_POSTERS[key], timeout=8)
            if r.ok:
                resp = make_response(r.content)
                resp.headers['Content-Type'] = r.headers.get('Content-Type', 'image/jpeg')
                resp.headers['Cache-Control'] = 'public, max-age=86400'
                return resp
        except Exception:
            pass
        return '', 502
    if not (key.startswith('/library/') or key.startswith('/photo/')):
        return '', 403
    # Restrict to safe path characters only — prevents injection via crafted keys.
    if not re.fullmatch(r'[/\w.\-]+', key):
        return '', 403
    try:
        width  = max(1, min(int(request.args.get('w', '80')),  2000))
        height = max(1, min(int(request.args.get('h', '120')), 2000))
    except (ValueError, TypeError):
        return '', 400
    try:
        resp = requests.get(
            PLEX_URL.rstrip('/') + '/photo/:/transcode',
            params={
                'url': key,
                'width': width,
                'height': height,
                'minSize': 1,
                'upscale': 1,
                'X-Plex-Token': PLEX_TOKEN,
            },
            timeout=10,
        )
        if resp.ok:
            # Map the response Content-Type to a known-safe literal from a
            # whitelist.  This breaks any taint originating from the user-
            # supplied 'key' parameter flowing into send_file's mimetype arg,
            # since the value assigned to ct is always one of our own strings.
            _SAFE_CT = {
                'image/jpeg', 'image/png', 'image/gif',
                'image/webp', 'image/bmp', 'image/tiff',
            }
            raw_ct = resp.headers.get('Content-Type', '').split(';')[0].strip()
            ct = raw_ct if raw_ct in _SAFE_CT else 'image/jpeg'
            body = resp.content
            # Validate response starts with a known image magic-byte signature.
            # This breaks the taint chain — if Plex returns anything other than
            # a real image (e.g. an HTML error page), we refuse to forward it.
            _IMAGE_MAGIC = (
                b'\xff\xd8\xff',        # JPEG
                b'\x89PNG\r\n',         # PNG
                b'GIF8',                # GIF
                b'RIFF',                # WebP (RIFF....WEBP)
                b'BM',                  # BMP
            )
            if not any(body.startswith(magic) for magic in _IMAGE_MAGIC):
                return '', 502
            # make_response is neither a file-path sink (send_file) nor an
            # HTML sink (raw tuple return), so CodeQL's path-injection rule
            # is not triggered.  Content-Type is set explicitly from our
            # already-sanitised whitelist value.
            response = make_response(body)
            response.content_type = ct
            response.headers['Cache-Control'] = 'public, max-age=3600'
            response.headers['X-Content-Type-Options'] = 'nosniff'
            return response
        return '', 404
    except Exception as exc:
        log.warning("Thumb proxy error: %s", exc)
        return '', 404


@app.route('/api/scan/library', methods=['POST'])
@csrf.exempt
@requires_auth
def api_scan_library():
    """Trigger a full Plex library scan on a specific section."""
    data = request.get_json(silent=True) or {}
    section_id = str(data.get('section_id', '')).strip()
    if not section_id:
        return jsonify({'error': 'section_id required'}), 400
    plex_instance = get_plex()
    if not plex_instance:
        return jsonify({'error': 'Plex not connected'}), 503
    try:
        library = plex_instance.library.sectionByID(int(section_id))
        library.update()
        log.info("[MANUAL] Full scan triggered for library '%s' (section %s)", library.title, section_id)
        return jsonify({'status': 'ok', 'library': library.title})
    except Exception as exc:
        log.error("[MANUAL] Full scan error for section %s: %s", section_id, exc)
        return jsonify({'error': 'Failed to trigger full scan'}), 500


@app.route('/api/libraries')
@requires_auth
def api_libraries():
    """Return the list of Plex library sections."""
    if session.get('demo'):
        return jsonify({'libraries': [
            {'id': '1', 'title': 'TV Shows', 'type': 'show'},
            {'id': '2', 'title': 'Movies', 'type': 'movie'},
        ]})
    plex_instance = get_plex()
    if not plex_instance:
        return jsonify({'error': 'Plex not connected', 'libraries': []}), 503
    try:
        libs = [{'id': str(s.key), 'title': s.title, 'type': s.type}
                for s in plex_instance.library.sections()]
        return jsonify({'libraries': libs})
    except Exception as exc:
        log.error("[LIBRARIES] Failed to fetch Plex library sections: %s", exc)
        return jsonify({'error': 'Failed to fetch libraries', 'libraries': []}), 500


# ---------------------------------------------------------------------------
# Settings page
# ---------------------------------------------------------------------------

# (env_name, global_name, label, kind, group, placeholder)
# kind: text | password | url | duration | int | bool | json
SETTINGS_SPEC = [
    ("PLEX_URL", "PLEX_URL", "Plex URL", "url", "Plex Server", "http://192.168.1.100:32400"),
    ("PLEX_TOKEN", "PLEX_TOKEN", "Plex Token", "password", "Plex Server", "your-plex-token"),
    ("PLEXAPI_HEADER_IDENTIFIER", "PLEX_IDENTIFIER", "Client Identifier", "text", "Plex Server", "media-servarr-sync"),
    ("PLEX_TIMEOUT", "PLEX_TIMEOUT", "Plex Timeout", "duration", "Plex Server", "60"),

    ("SONARR_URL", "SONARR_URL", "Sonarr URL", "url", "Sonarr / Radarr", "http://192.168.1.100:8989"),
    ("SONARR_API_KEY", "SONARR_API_KEY", "Sonarr API Key", "password", "Sonarr / Radarr", ""),
    ("RADARR_URL", "RADARR_URL", "Radarr URL", "url", "Sonarr / Radarr", "http://192.168.1.100:7878"),
    ("RADARR_API_KEY", "RADARR_API_KEY", "Radarr API Key", "password", "Sonarr / Radarr", ""),

    ("USE_RCLONE", "USE_RCLONE", "Enable Rclone", "bool", "Rclone", ""),
    ("RCLONE_RC_URL", "RCLONE_RC_URL", "Rclone RC URL", "url", "Rclone", "http://192.168.1.100:5572"),
    ("RCLONE_RC_USER", "RCLONE_RC_USER", "Rclone RC User", "text", "Rclone", ""),
    ("RCLONE_RC_PASS", "RCLONE_RC_PASS", "Rclone RC Password", "password", "Rclone", ""),
    ("RCLONE_MOUNT_ROOT", "RCLONE_MOUNT_ROOT", "Rclone Mount Root", "text", "Rclone", "/mnt/media"),

    ("WEBHOOK_DELAY", "WEBHOOK_DELAY", "Webhook Delay", "duration", "Timing", "30s"),
    ("MINIMUM_AGE", "MINIMUM_AGE", "Minimum File Age", "duration", "Timing", "0"),
    ("SYNC_COOLDOWN", "SYNC_COOLDOWN", "Sync Cooldown", "duration", "Timing", "5m"),
    ("HISTORY_DAYS", "HISTORY_DAYS", "History Retention (days)", "int", "Timing", "7"),

    ("AUTO_RETRY", "AUTO_RETRY", "Retry Failed Syncs Automatically", "bool", "Auto Retry", ""),
    ("AUTO_RETRY_DELAY", "AUTO_RETRY_DELAY", "Retry After", "duration", "Auto Retry", "15m"),
    ("AUTO_RETRY_ATTEMPTS", "AUTO_RETRY_ATTEMPTS", "Attempts per Failure", "int", "Auto Retry", "3"),

    ("PATH_REPLACEMENTS", "PATH_REPLACEMENTS", "Path Replacements", "json", "Path Mappings",
     '{ "/data/tv": "/mnt/media/tv" }'),
    ("RCLONE_PATH_REPLACEMENTS", "RCLONE_PATH_REPLACEMENTS", "Rclone Path Replacements", "json", "Path Mappings",
     '{ "/data/tv": "/mnt/media/tv" }'),
    ("SECTION_MAPPING", "SECTION_MAPPING", "Plex Section Mapping", "json", "Path Mappings",
     '{ "/mnt/media/tv": "1" }'),

    ("MANUAL_USER", "MANUAL_USER", "Username", "text", "Manual UI Login", "admin"),
    ("MANUAL_PASS", "MANUAL_PASS", "Password", "admin_password", "Manual UI Login",
     "Leave blank to keep the current password"),
    ("SECRET_KEY", "SECRET_KEY", "Session Secret Key", "password", "Manual UI Login", ""),
    ("SESSION_COOKIE_SECURE", "SESSION_COOKIE_SECURE", "Secure Session Cookie", "choice",
     "Manual UI Login", ""),

    ("ONBOARD_WIKI_URL", "ONBOARD_WIKI_URL", "Wiki / Setup Guide URL", "url", "Onboarding Links", ""),
    ("ONBOARD_REQUEST_URL", "ONBOARD_REQUEST_URL", "Content Request URL", "url", "Onboarding Links", ""),
    ("PUBLIC_URL", "PUBLIC_URL", "Public URL (for invite links)", "base_url", "Onboarding Links",
     "https://sync.example.com"),

    ("NOTIFY_URLS", "NOTIFY_URLS", "Notification URLs", "urls", "Notifications",
     "discord://webhook_id/webhook_token\nntfy://ntfy.sh/my-topic\nhttps://my-host/hook"),
    ("NOTIFY_ON", "NOTIFY_ON", "Notify On", "choice", "Notifications", ""),
    ("NOTIFY_MENTION", "NOTIFY_MENTION", "Mention / Tag", "mentions", "Notifications",
     "@everyone  ·  user:123456789012345678  ·  role:987654321098765432"),
    ("NOTIFY_MENTION_ON", "NOTIFY_MENTION_ON", "Mention On", "choice", "Notifications", ""),
    ("NOTIFIARR_DELIVERY", "NOTIFIARR_DELIVERY", "Notifiarr Delivery", "choice", "Notifications", ""),
    ("NOTIFIARR_MENTION_EMOJI", "NOTIFIARR_MENTION_EMOJI", "Notifiarr Mention Emoji", "text",
     "Notifications", "e.g. 🔔 — blank for none (Direct delivery only)"),

    ("APNS_KEY_ID", "APNS_KEY_ID", "APNs Key ID", "text", "iPhone Push", "ABC123DEFG"),
    ("APNS_TEAM_ID", "APNS_TEAM_ID", "Apple Team ID", "text", "iPhone Push", "DEF456GHIJ"),
    ("APNS_AUTH_KEY", "APNS_AUTH_KEY", "APNs Auth Key (.p8)", "password", "iPhone Push",
     "-----BEGIN PRIVATE KEY----- … or /data/AuthKey.p8"),
    ("APNS_TOPIC", "APNS_TOPIC", "App Bundle ID", "text", "iPhone Push", APNS_DEFAULT_TOPIC),
]

# Allowed values for "choice" fields, keyed by env name.
SETTINGS_CHOICES = {
    "SESSION_COOKIE_SECURE": [
        ("auto",   "Auto — when the page is served over HTTPS"),
        ("always", "Always — HTTPS only"),
        ("off",    "Never"),
    ],
    "NOTIFY_MENTION_ON": [
        ("error", "Failures only"),
        ("all",   "Every notification"),
    ],
    "NOTIFIARR_DELIVERY": [
        ("apprise", "Through Apprise — tag after a fixed 👉, repeated in the message"),
        ("direct",  "Direct to Notifiarr — your own emoji, tag shown once"),
    ],
    "NOTIFY_ON": [
        ("error", "Failures only"),
        ("all",   "Every sync"),
        ("off",   "Disabled"),
    ],
}


def _validate_setting(env_name: str, kind: str, label: str, raw: str) -> tuple:
    """Validate one submitted Settings field.

    Returns (normalized_value, error_message). Exactly one is meaningful:
    error_message is None when the value is good. An empty value is always
    accepted — it means "unset, fall back to the default".
    """
    if kind == "bool":
        return ("true" if raw else "false"), None

    if kind == "admin_password":
        # Blank keeps the current password. The field is never pre-filled, so
        # without this every save would replace the password with "".
        # Not stripped: login compares exactly what was typed, so trimming
        # here would store a password the admin can't type.
        if not (raw or "").strip():
            return None, None
        return hash_admin_password(raw), None

    raw = (raw or "").strip()

    if kind == "json":
        raw = raw or "{}"
        try:
            parsed = json.loads(raw)
        except (json.JSONDecodeError, ValueError):
            return "", f"{label} is not valid JSON"
        if not isinstance(parsed, dict):
            return "", f"{label} must be a JSON object"
        return raw, None

    if kind == "choice":
        allowed = [v for v, _lbl in SETTINGS_CHOICES.get(env_name, [])]
        if raw and allowed and raw not in allowed:
            return "", f"{label} must be one of: {', '.join(allowed)}"
        if env_name == "SESSION_COOKIE_SECURE" and raw == "always" and not request_is_https():
            # A Secure cookie set over plain HTTP is discarded by the browser, so
            # saving this from an http:// page would end the session on the spot
            # and every later login would fail the same way.
            return "", (f"{label}: you're connected over plain HTTP, so \"Always\" would log you "
                        "out immediately and block every later login — open the page over "
                        "HTTPS first, or use Auto")
        return raw, None

    if kind == "urls" and raw:
        unsupported = [redact_notify_url(u) for u in parse_notify_urls(raw)
                       if not notify_url_supported(u)]
        if unsupported:
            return "", (f"{label}: unsupported or malformed target(s): "
                        + ", ".join(unsupported))
        return raw, None

    if kind == "mentions" and raw:
        dangling = [t for t in re.split(r'[,\s]+', raw)
                    if t.strip().lower() in ('user:', 'role:')]
        if dangling:
            return "", f"{label}: {', '.join(dangling)} needs an id after the colon"
        return raw, None

    if kind == "base_url" and raw:
        u = urllib.parse.urlparse(raw)
        if u.scheme not in ("http", "https") or not u.netloc or u.query or u.fragment or u.params:
            return "", f"{label} must be a web address like https://sync.example.com"
        return raw.rstrip("/"), None

    if env_name == "APNS_AUTH_KEY" and raw:
        try:
            _load_apns_key(raw)
        except ValueError as exc:
            return "", f"{label}: {exc}"
        return raw, None

    if env_name in ("APNS_KEY_ID", "APNS_TEAM_ID") and raw:
        if not re.fullmatch(r"[A-Z0-9]{10}", raw):
            return "", f"{label} is the 10-character id from your Apple Developer account, like ABC123DEFG"
        return raw, None

    if env_name == "AUTO_RETRY_ATTEMPTS" and raw:
        if not raw.isdigit() or not 1 <= int(raw) <= AUTO_RETRY_MAX_ATTEMPTS:
            return "", f"{label} must be a whole number from 1 to {AUTO_RETRY_MAX_ATTEMPTS}"
        return raw, None

    if env_name == "AUTO_RETRY_DELAY" and raw:
        if parse_duration(raw) < AUTO_RETRY_MIN_DELAY:
            return "", f"{label} must be at least 1m, written like 15m, 2h or 900"
        return raw, None

    if kind == "int" and raw:
        try:
            int(raw)
        except ValueError:
            return "", f"{label} must be a whole number"
        return raw, None

    if kind == "duration" and raw:
        if parse_duration(raw) <= 0 and raw not in ("0", "0s"):
            return "", f"{label} must be a duration like 30s, 5m, 1h or a plain number of seconds"
        return raw, None

    return raw, None


def _settings_view_model() -> list:
    """Build the grouped settings list for the Settings page template."""
    groups = {}
    for env_name, global_name, label, kind, group, placeholder in SETTINGS_SPEC:
        value = globals().get(global_name, "")
        if kind == "admin_password":
            value = ""        # never send the password, or its hash, to the browser
        if kind == "json" and isinstance(value, dict):
            value = json.dumps(value, indent=2)
        groups.setdefault(group, []).append({
            "env_name": env_name,
            "label": label,
            "kind": kind,
            "placeholder": placeholder,
            "value": value,
            "options": SETTINGS_CHOICES.get(env_name, []),
            "from_env": _cfg_is_env(env_name),
        })
    return [{"name": name, "fields": fields} for name, fields in groups.items()]


@app.route('/settings', methods=['GET', 'POST'])
@requires_auth
def settings_page():
    message = ""
    msg_class = "info"

    if request.method == 'POST':
        # Validate the whole form before writing anything. Committing field by
        # field meant a bad value halfway down persisted every field above it
        # while skipping the load_config() reload, leaving the stored settings
        # and the running config out of sync.
        pending: dict = {}
        errors: list = []
        for env_name, _global_name, label, kind, _group, _placeholder in SETTINGS_SPEC:
            if _cfg_is_env(env_name):
                continue  # locked — env var always wins, ignore any submitted value
            value, err = _validate_setting(env_name, kind, label,
                                           request.form.get(env_name, ""))
            if err:
                errors.append(err)
            elif value is not None:          # None: leave this setting untouched
                pending[env_name] = value

        if errors:
            message = "✗ " + "; ".join(errors)
            msg_class = "error"
        else:
            for env_name, value in pending.items():
                settings_store.set(env_name, value)
            load_config()
            invalidate_plex()
            message = "✓ Settings saved"
            msg_class = "success"

            # "Save & Send Test" — notify using the configuration that was
            # just persisted, so the URL POSTed to is always a validated
            # config value rather than a string off the wire.
            if request.form.get('action') == 'save_and_test':
                if not NOTIFY_URLS:
                    message = "✓ Settings saved — add a Notification URL to send a test"
                    msg_class = "warn"
                else:
                    sent, detail = send_notification({
                        "test": True,
                        "status": "ok",
                        "label": "TEST",
                        "ts": now_local().isoformat(),
                    })
                    if sent:
                        message = f"✓ Settings saved — test notification sent to {detail}"
                    else:
                        message = f"✓ Settings saved, but the test notification failed: {detail}"
                        msg_class = "warn"

    if request.method == 'GET' and request.args.get('app_revoked'):
        message, msg_class = "✓ Device signed out", "success"
    return render_template('settings.html', groups=_settings_view_model(),
                            message=message, msg_class=msg_class,
                            app_devices=_app_devices_view_model())


def _app_devices_view_model() -> list:
    """Companion-app sign-ins for the Settings page's Connected apps card."""
    def fmt(ts):
        return datetime.fromtimestamp(ts, LOCAL_TZ).strftime("%Y-%m-%d %H:%M") if ts else "never"
    return [{"id": d["id"], "name": d["name"], "created": fmt(d["created_at"]),
             "last_used": fmt(d["last_used_at"]), "last_ip": d["last_ip"] or "",
             "push": bool(d.get("push"))}
            for d in api_tokens.list()]


@app.route('/settings/apps/<int:device_id>/revoke', methods=['POST'])
@requires_auth
def settings_revoke_app(device_id):
    """Sign a companion-app device out; its token stops working immediately."""
    if api_tokens.revoke(device_id):
        log.info("[APP] Device #%d signed out from the Settings page", device_id)
    return redirect(url_for('settings_page', app_revoked=1))


@app.route('/api/plex/discover', methods=['POST'])
@csrf.exempt
@requires_auth
def api_plex_discover():
    """List Plex Media Server resources tied to the account behind the
    current (or a candidate) Plex token, for the Settings page picker."""
    body = request.get_json(silent=True) or {}
    token = body.get('token') or PLEX_TOKEN
    if not token:
        return jsonify({'error': 'No Plex token available yet — sign in or enter a token first'}), 400
    try:
        account = MyPlexAccount(token=token)
        servers = []
        for resource in account.resources():
            if 'server' not in (resource.provides or '').split(','):
                continue
            if not resource.owned:
                continue  # skip servers shared with this account, not owned/administered by it
            connections = [
                {'uri': c.uri, 'local': c.local, 'address': c.address, 'port': c.port}
                for c in resource.connections
            ]
            servers.append({'name': resource.name, 'client_identifier': resource.clientIdentifier,
                             'connections': connections})
        return jsonify({'servers': servers})
    except Exception as exc:
        log.error("[SETTINGS] Plex server discovery failed: %s", exc)
        return jsonify({'error': 'Failed to fetch servers from plex.tv'}), 502


_TILE_CACHE_DIR = "/data/tile_cache"
_TILE_CACHE_REAL = os.path.realpath(_TILE_CACHE_DIR)
_PNG_MAGIC = b'\x89PNG\r\n\x1a\n'
_TILE_MAX_AGE = 86400  # 24 h


@app.route('/api/maptile/<int:z>/<int:x>/<int:y>.png')
@requires_auth
def api_maptile(z, x, y):
    """Proxy and cache OpenStreetMap tiles server-side (24 h disk cache)."""
    if not (0 <= z <= 19 and 0 <= x < 2**z and 0 <= y < 2**z):
        return '', 400

    # Resolve the cache path and confirm it stays within _TILE_CACHE_DIR.
    # os.path.realpath + startswith is CodeQL's recognised path-injection sanitizer.
    candidate = os.path.realpath(os.path.join(_TILE_CACHE_DIR, str(z), str(x), f"{y}.png"))
    if not candidate.startswith(_TILE_CACHE_REAL + os.sep):
        return '', 400
    cache_path = candidate

    # Serve from disk cache if the file exists and is fresh.
    if os.path.isfile(cache_path) and (time.time() - os.path.getmtime(cache_path)) < _TILE_MAX_AGE:
        return send_file(cache_path, mimetype='image/png',
                         max_age=_TILE_MAX_AGE, conditional=True)

    url = f"https://tile.openstreetmap.org/{z}/{x}/{y}.png"
    try:
        r = requests.get(url, timeout=10, headers={'User-Agent': 'media-servarr-sync/1.0'})
        if not r.ok:
            return '', r.status_code
        data = r.content
        if data[:8] != _PNG_MAGIC:
            log.debug("Map tile response is not a valid PNG %s/%s/%s", z, x, y)
            return '', 502
        # Write validated PNG to disk; all responses are served from the
        # cache file, decoupling the HTTP response from upstream content.
        os.makedirs(os.path.dirname(cache_path), exist_ok=True)
        with open(cache_path, 'wb') as fh:
            fh.write(data)
        return send_file(cache_path, mimetype='image/png',
                         max_age=_TILE_MAX_AGE, conditional=True)
    except Exception as exc:
        log.debug("Map tile fetch failed %s/%s/%s: %s", z, x, y, exc)
        return '', 502


@app.route('/api/geoip')
@requires_auth
def api_geoip():
    """Proxy IP geolocation via ipinfo.io with server-side caching."""
    ip = request.args.get('ip', '').strip()
    if not ip:
        return jsonify({'error': 'no ip'}), 400
    if session.get('demo') and ip in _DEMO_GEO:
        return jsonify(_DEMO_GEO[ip])
    # Normalize and validate the IP; reject if private/invalid.
    try:
        safe_ip = str(ipaddress.ip_address(ip))
    except ValueError:
        return jsonify({'error': 'invalid ip'}), 400
    addr = ipaddress.ip_address(safe_ip)
    if not addr.is_global:
        return jsonify({'private': True, 'ip': safe_ip})
    now = time.time()
    with _geo_cache_lock:
        cached = _geo_cache.get(safe_ip)
        if cached:
            if cached.get('_error'):
                # Return cached failure for 5 minutes to avoid hammering the API
                if now - cached.get('_ts', 0) < 300:
                    return jsonify({'error': 'Geolocation lookup failed.'}), 500
            elif now - cached.get('_ts', 0) < 86400:
                out = dict(cached)
                out.pop('_ts', None)
                return jsonify(_sanitize_floats(out))
    try:
        r = requests.get(f'https://ipinfo.io/{safe_ip}/json', timeout=5)
        raw = r.json()
        # Normalize ipinfo.io response to ip-api.com field names expected by the frontend
        lat, lon = None, None
        if raw.get('loc'):
            try:
                lat, lon = (float(x) for x in raw['loc'].split(',', 1))
            except ValueError:
                pass
        data = {
            'status':     'success',
            'query':      safe_ip,
            'city':       raw.get('city', ''),
            'country':    raw.get('country', ''),
            'countryCode': raw.get('country', ''),
            'regionName': raw.get('region', ''),
            'lat':        lat,
            'lon':        lon,
            'isp':        raw.get('org', ''),
            'org':        raw.get('org', ''),
            '_ts':        now,
        }
        with _geo_cache_lock:
            _geo_cache_put(safe_ip, data)
        out = dict(data)
        out.pop('_ts', None)
        return jsonify(_sanitize_floats(out))
    except Exception as exc:
        log.warning("GeoIP lookup failed for ip=%r: %s", request.args.get('ip'), exc)
        with _geo_cache_lock:
            _geo_cache_put(safe_ip, {'_error': True, '_ts': now})
        return jsonify({'error': 'Geolocation lookup failed.'}), 500


# ---------------------------------------------------------------------------
# Invite management routes (admin)
# ---------------------------------------------------------------------------

def _invite_validity(invite: dict) -> Optional[str]:
    """Return an error string if the invite cannot be used, else None."""
    if not invite:
        return 'This invite link is not valid.'
    if invite.get('status') == 'revoked':
        return 'This invite link has been revoked.'
    le = invite.get('link_expires_at')
    if le and int(time.time()) > le:
        return 'This invite link has expired.'
    max_uses = invite.get('max_uses', 0)
    if max_uses > 0 and invite.get('uses', 0) >= max_uses:
        return 'This invite has reached its maximum number of uses.'
    return None


def _plex_section_names(plex_instance, section_ids: list) -> list[str]:
    try:
        all_sections = {str(s.key): s.title for s in plex_instance.library.sections()}
        if section_ids:
            return [all_sections.get(str(sid), str(sid)) for sid in section_ids]
        return list(all_sections.values())
    except Exception:
        return []


def invite_url(token: str) -> str:
    """The link to send someone for an invite. PUBLIC_URL when set; otherwise
    the address this request came in on, which only works for people who can
    reach that address too."""
    base = PUBLIC_URL or (request.host_url.rstrip('/') if has_request_context() else "")
    return f"{base}/invite/{token}"


app.jinja_env.globals["invite_url"] = invite_url


def _plex_libraries() -> tuple:
    """([{'id', 'title', 'type'}], error) for the invite pages."""
    plex_instance = get_plex()
    if not plex_instance:
        return [], None
    try:
        return [{'id': str(s.key), 'title': s.title, 'type': s.type}
                for s in plex_instance.library.sections()], None
    except Exception as exc:
        return [], str(exc)


def _invites_with_grants(libraries: list) -> list:
    """Every invite, newest first, with its grants, library names and state."""
    invites    = invite_db.list_all()
    grants_by_invite: dict = {}
    for g in invite_db.get_grants():
        grants_by_invite.setdefault(g['invite_id'], []).append(g)

    now = int(time.time())
    lib_map = {lib['id']: lib['title'] for lib in libraries}
    for inv in invites:
        inv['grants'] = grants_by_invite.get(inv['id'], [])
        try:
            inv['section_ids'] = json.loads(inv.get('section_ids', '[]') or '[]')
        except Exception:
            inv['section_ids'] = []
        inv['section_names'] = [lib_map.get(str(sid), str(sid)) for sid in inv['section_ids']]
        le = inv.get('link_expires_at')
        inv['link_expired']  = bool(le and now > le)
        inv['max_reached']   = inv.get('max_uses', 0) > 0 and inv.get('uses', 0) >= inv.get('max_uses', 0)
        inv['is_active']     = inv.get('status') == 'active' and not inv['link_expired'] and not inv['max_reached']
        inv['state'] = ('active' if inv['is_active'] else 'revoked' if inv.get('status') == 'revoked'
                        else 'expired' if inv['link_expired'] else 'full')
    return invites


def _revoke_grant(grant_id: int):
    """Remove the Plex user behind a grant and mark it revoked. Returns None
    if there's no such grant, '' when Plex removed them, else a short reason.
    The reason is a fixed phrase: the exception itself goes to the log only."""
    matched = invite_db.get_grant(grant_id)
    if not matched:
        return None
    plex_error = ""
    try:
        plex_instance = get_plex()
        if plex_instance:
            account = plex_instance.myPlexAccount()
            account.removeFriend(matched['plex_username'])
            log.info("[INVITE] Manually revoked Plex access for '%s'", matched['plex_username'])
        else:
            plex_error = "Plex isn't connected"
    except Exception as exc:
        plex_error = "Plex refused the removal"
        log.warning("[INVITE] Error revoking Plex friend '%s': %s", matched.get('plex_username'), exc)
    invite_db.revoke_grant(grant_id)
    return plex_error


@app.route('/invites', methods=['GET'])
@requires_auth
def invites_page():
    if session.get('demo'):
        return render_template('invites.html', invites=_DEMO_INVITES,
                               libraries=[{"id": "1", "title": "TV Shows", "type": "show"},
                                          {"id": "2", "title": "Movies", "type": "movie"}],
                               plex_error=None, demo=True)

    libraries, plex_error = _plex_libraries()
    return render_template('invites.html', invites=_invites_with_grants(libraries), libraries=libraries,
                           plex_error=plex_error, demo=session.get('demo', False))


@app.route('/invites/create', methods=['POST'])
@requires_auth
def create_invite():
    label             = request.form.get('label', '').strip()
    section_ids       = request.form.getlist('sections')
    allow_sync        = 'allow_sync' in request.form
    allow_channels    = 'allow_channels' in request.form
    home_user         = 'home_user' in request.form
    duration_days     = safe_int(request.form.get('duration_days'), 0, minimum=0)
    max_uses          = safe_int(request.form.get('max_uses'), 1, minimum=0)
    link_expires_days = safe_int(request.form.get('link_expires_days'), 7, minimum=0)
    invite_db.create(label, section_ids, allow_sync, allow_channels, home_user,
                     duration_days, max_uses, link_expires_days)
    return redirect(url_for('invites_page'))


@app.route('/invites/revoke/<token>', methods=['POST'])
@requires_auth
def revoke_invite(token):
    invite_db.revoke_invite(token)
    return redirect(url_for('invites_page'))


@app.route('/invites/revoke_grant/<int:grant_id>', methods=['POST'])
@requires_auth
def revoke_grant(grant_id):
    _revoke_grant(grant_id)
    return redirect(url_for('invites_page'))


# ---------------------------------------------------------------------------
# Public invite / onboarding routes
# ---------------------------------------------------------------------------

@app.route('/invite/<token>', methods=['GET'])
def invite_onboard(token):
    invite = invite_db.get(token)
    err = _invite_validity(invite)
    if err:
        return render_template('invite_onboard.html', error=err, step='error',
                               invite=invite, section_names=[], token=token,
                               plex_server_name='', plex_username='',
                               plex_url=PLEX_URL,
                               onboard_wiki_url=ONBOARD_WIKI_URL,
                               onboard_request_url=ONBOARD_REQUEST_URL)

    plex_instance   = get_plex()
    plex_server_name = getattr(plex_instance, 'friendlyName', '') if plex_instance else ''
    section_ids     = json.loads(invite.get('section_ids', '[]') or '[]')
    section_names   = _plex_section_names(plex_instance, section_ids) if plex_instance else []

    step = request.args.get('step', 'welcome')
    return render_template(
        'invite_onboard.html',
        invite=invite, section_names=section_names, step=step,
        token=token, error=None,
        plex_server_name=plex_server_name, plex_username='',
        plex_url=PLEX_URL,
        onboard_wiki_url=ONBOARD_WIKI_URL,
        onboard_request_url=ONBOARD_REQUEST_URL,
    )


@app.route('/invite/<token>/accept', methods=['POST'])
def accept_invite(token):
    invite = invite_db.get(token)
    err = _invite_validity(invite)
    if err:
        return render_template('invite_onboard.html', error=err, step='error',
                               invite=invite, section_names=[], token=token,
                               plex_server_name='', plex_username='',
                               plex_url=PLEX_URL,
                               onboard_wiki_url=ONBOARD_WIKI_URL,
                               onboard_request_url=ONBOARD_REQUEST_URL)

    plex_username    = request.form.get('plex_username', '').strip()
    plex_instance    = get_plex()
    plex_server_name = getattr(plex_instance, 'friendlyName', '') if plex_instance else ''

    if not plex_username:
        return render_template('invite_onboard.html', invite=invite, step='accept',
                               error='Please enter your Plex username or email.',
                               token=token, section_names=[], plex_server_name=plex_server_name,
                               plex_username='',
                               plex_url=PLEX_URL,
                               onboard_wiki_url=ONBOARD_WIKI_URL,
                               onboard_request_url=ONBOARD_REQUEST_URL)

    if not plex_instance:
        return render_template('invite_onboard.html', invite=invite, step='accept',
                               error='Server error: cannot connect to Plex. Please try again later.',
                               token=token, section_names=[], plex_server_name=plex_server_name,
                               plex_username=plex_username,
                               plex_url=PLEX_URL,
                               onboard_wiki_url=ONBOARD_WIKI_URL,
                               onboard_request_url=ONBOARD_REQUEST_URL)
    try:
        account       = plex_instance.myPlexAccount()
        section_ids   = json.loads(invite.get('section_ids', '[]') or '[]')
        all_lib       = plex_instance.library.sections()
        sections      = [s for s in all_lib if str(s.key) in [str(sid) for sid in section_ids]] \
                        if section_ids else None
        section_names = _plex_section_names(plex_instance, section_ids)

        account.inviteFriend(
            user=plex_username,
            server=plex_instance,
            sections=sections,
            allowSync=bool(invite.get('allow_sync')),
            allowCameraUpload=False,
            allowChannels=bool(invite.get('allow_channels')),
        )
        invite_db.record_acceptance(invite['id'], plex_username, invite.get('duration_days', 0))
        log.info("[INVITE] '%s' accepted invite '%s'", plex_username, invite.get('label', token))

        return render_template(
            'invite_onboard.html',
            step='done', invite=invite, section_names=section_names,
            token=token, error=None,
            plex_server_name=plex_server_name, plex_username=plex_username,
            plex_url=PLEX_URL,
            onboard_wiki_url=ONBOARD_WIKI_URL,
            onboard_request_url=ONBOARD_REQUEST_URL,
        )
    except Exception as exc:
        err = str(exc)
        log.error("[INVITE] Acceptance error for '%s': %s", plex_username, exc)
        if 'already' in err.lower() or 'exist' in err.lower():
            user_err = f"'{plex_username}' may already have access, or has already been invited."
        elif 'not found' in err.lower() or 'invalid' in err.lower() or '404' in err:
            user_err = f"Plex account '{plex_username}' not found. Please check your username or email."
        else:
            user_err = "Could not process the invite. Please try again or contact the server owner."
        return render_template(
            'invite_onboard.html',
            invite=invite, step='accept', error=user_err,
            token=token, section_names=[], plex_server_name=plex_server_name,
            plex_username=plex_username,
            plex_url=PLEX_URL,
            onboard_wiki_url=ONBOARD_WIKI_URL,
            onboard_request_url=ONBOARD_REQUEST_URL,
        )


# ---------------------------------------------------------------------------
# PWA – manifest + service worker (served at root scope)
# ---------------------------------------------------------------------------

@app.route('/manifest.json')
def pwa_manifest():
    """Return the PWA web app manifest."""
    manifest = {
        "name": "Media Servarr Sync",
        "short_name": "ServarrSync",
        "description": "Sonarr/Radarr → Plex webhook sync dashboard",
        "start_url": "/",
        "display": "standalone",
        "background_color": "#0d0d0f",
        "theme_color": "#e5a00d",
        "icons": [
            {
                "src": "/static/icon.svg",
                "sizes": "any",
                "type": "image/svg+xml",
                "purpose": "any"
            },
            {
                "src": "/static/icon.svg",
                "sizes": "any",
                "type": "image/svg+xml",
                "purpose": "maskable"
            }
        ]
    }
    resp = jsonify(manifest)
    resp.headers['Content-Type'] = 'application/manifest+json'
    return resp


@app.route('/sw.js')
def service_worker():
    """Serve the PWA service worker at root scope (required for full-origin control)."""
    js = """\
// Media Servarr Sync – minimal service worker for PWA installability
// Network-only: no caching so real-time data (webhooks, now-playing) is always fresh.
self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', e => e.waitUntil(clients.claim()));
self.addEventListener('fetch', e => e.respondWith(fetch(e.request)));
"""
    resp = make_response(js)
    resp.headers['Content-Type'] = 'application/javascript'
    resp.headers['Service-Worker-Allowed'] = '/'
    return resp


# ---------------------------------------------------------------------------
# Startup
# ---------------------------------------------------------------------------

def _handle_shutdown(signum, frame):
    log.info("Shutdown signal received, stopping worker...")
    _worker_alive.clear()
    sys.exit(0)


_REDACT_RE = re.compile(r'token|pass|secret|key|credential|auth', re.IGNORECASE)


def _log_env():
    """Log all environment variables, redacting sensitive ones."""
    log.info("=== Environment ===")
    for name, value in sorted(os.environ.items()):
        display = "***REDACTED***" if _REDACT_RE.search(name) else value
        log.info("  %-40s = %s", name, display)
    log.info("===================")


# ---------------------------------------------------------------------------
# Companion app API (/api/v1)
# ---------------------------------------------------------------------------
#
# The Android app authenticates with a per-device bearer token instead of the
# web UI's session cookie. Every /api/v1 route reads the token from the
# Authorization header and nothing else: no cookie is ever consulted, so
# CSRF doesn't apply and the blueprint is exempt from it. Where the web UI
# already has a JSON endpoint, the v1 route calls that same handler without
# its session check (`view.__wrapped__`), so the two can't drift apart.
# Those handlers only read the session for demo mode, which a token request
# never has; keep it that way.

class ApiTokenStore:
    """Per-device bearer tokens for the companion app, in settings.db.

    Only a SHA-256 of each token is stored. Tokens are 32 random bytes, so a
    fast hash is enough, and a copy of the database can't be replayed.
    """
    def __init__(self, db_path: str = "/data/settings.db"):
        self._db_path = db_path
        self._lock = threading.Lock()
        os.makedirs(os.path.dirname(db_path), exist_ok=True)
        with sqlite3.connect(self._db_path) as conn:
            conn.execute("""
                CREATE TABLE IF NOT EXISTS api_tokens (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    name TEXT NOT NULL,
                    token_hash TEXT NOT NULL UNIQUE,
                    created_at REAL NOT NULL,
                    last_used_at REAL,
                    last_ip TEXT
                )
            """)
            # An iPhone's APNs device token, and whether it came from a
            # production (TestFlight/App Store) or sandbox (Xcode) build.
            existing = {r[1] for r in conn.execute("PRAGMA table_info(api_tokens)")}
            if "push_token" not in existing:
                conn.execute("ALTER TABLE api_tokens ADD COLUMN push_token TEXT")
            if "push_env" not in existing:
                conn.execute("ALTER TABLE api_tokens ADD COLUMN push_env TEXT")
            conn.commit()

    @staticmethod
    def _hash(token: str) -> str:
        return hashlib.sha256(token.encode("utf-8")).hexdigest()

    def create(self, name: str) -> tuple:
        """Issue a token. Returns (id, token); the token is never stored."""
        token = _secrets.token_urlsafe(32)
        with self._lock, sqlite3.connect(self._db_path) as conn:
            cur = conn.execute(
                "INSERT INTO api_tokens (name, token_hash, created_at) VALUES (?, ?, ?)",
                ((name or "App device")[:100], self._hash(token), time.time()))
            conn.commit()
            return cur.lastrowid, token

    def verify(self, token: str, ip: str = ""):
        """The token's row as a dict, or None. Records when it was last used."""
        if not token:
            return None
        with self._lock, sqlite3.connect(self._db_path) as conn:
            conn.row_factory = sqlite3.Row
            row = conn.execute("SELECT id, name, created_at, last_used_at FROM api_tokens"
                               " WHERE token_hash = ?", (self._hash(token),)).fetchone()
            if not row:
                return None
            now = time.time()
            if not row["last_used_at"] or now - row["last_used_at"] > 60:   # not a write per request
                conn.execute("UPDATE api_tokens SET last_used_at = ?, last_ip = ? WHERE id = ?",
                             (now, ip or "", row["id"]))
                conn.commit()
            return dict(row)

    def list(self) -> list:
        with self._lock, sqlite3.connect(self._db_path) as conn:
            conn.row_factory = sqlite3.Row
            return [dict(r) for r in conn.execute(
                "SELECT id, name, created_at, last_used_at, last_ip, push_token IS NOT NULL AS push"
                " FROM api_tokens ORDER BY id DESC")]

    def set_push(self, token_id: int, push_token: str, env: str):
        """Store a device's APNs token. A phone that signed in again has a new
        row, so the same APNs token is taken off any other row: one push each."""
        with self._lock, sqlite3.connect(self._db_path) as conn:
            conn.execute("UPDATE api_tokens SET push_token = NULL, push_env = NULL"
                         " WHERE push_token = ? AND id != ?", (push_token, token_id))
            conn.execute("UPDATE api_tokens SET push_token = ?, push_env = ? WHERE id = ?",
                         (push_token, env, token_id))
            conn.commit()

    def clear_push(self, token_id: int = None, push_token: str = None):
        """Forget a device's APNs token, by row or by the token APNs rejected."""
        with self._lock, sqlite3.connect(self._db_path) as conn:
            if token_id is not None:
                conn.execute("UPDATE api_tokens SET push_token = NULL, push_env = NULL WHERE id = ?", (token_id,))
            if push_token:
                conn.execute("UPDATE api_tokens SET push_token = NULL, push_env = NULL"
                             " WHERE push_token = ?", (push_token,))
            conn.commit()

    def push_target(self, token_id: int):
        """(push_token, env) for one device, or None."""
        with self._lock, sqlite3.connect(self._db_path) as conn:
            row = conn.execute("SELECT push_token, push_env FROM api_tokens WHERE id = ?"
                               " AND push_token IS NOT NULL", (token_id,)).fetchone()
            return tuple(row) if row else None

    def push_targets(self) -> list:
        """[(device id, push_token, env)] for every device that wants alerts."""
        with self._lock, sqlite3.connect(self._db_path) as conn:
            return [tuple(r) for r in conn.execute(
                "SELECT id, push_token, push_env FROM api_tokens WHERE push_token IS NOT NULL")]

    def revoke(self, token_id: int) -> bool:
        with self._lock, sqlite3.connect(self._db_path) as conn:
            cur = conn.execute("DELETE FROM api_tokens WHERE id = ?", (token_id,))
            conn.commit()
            return cur.rowcount > 0


api_tokens = ApiTokenStore()


# ---------------------------------------------------------------------------
# iPhone push notifications (APNs)
# ---------------------------------------------------------------------------

APNS_HOSTS = {"production": "https://api.push.apple.com",
              "sandbox": "https://api.sandbox.push.apple.com"}
# Apple wants a provider token reused for 20–60 minutes, not one per push.
APNS_TOKEN_LIFETIME = 45 * 60
_PEM_BEGIN = "-----BEGIN PRIVATE KEY-----"
_PEM_END = "-----END PRIVATE KEY-----"
# A .p8 key is about 250 bytes; nothing longer is read or parsed.
_APNS_KEY_MAX = 16 * 1024
# A key given as a path must live in the data volume or in Docker secrets.
_APNS_KEY_DIRS = tuple(os.path.realpath(d) for d in ("/data", "/run/secrets"))


def _apns_key_path(text: str):
    """The resolved path if it's inside an allowed directory, else None."""
    # os.path.realpath + startswith is CodeQL's recognised path-injection sanitizer.
    path = os.path.realpath(text)
    for root in _APNS_KEY_DIRS:
        if path.startswith(root + os.sep):
            return path
    return None


def _load_apns_key(raw: str):
    """The APNs signing key from a .p8 file's contents or a path to it.

    A browser's password field drops line breaks from a pasted key, so the
    PEM body is re-wrapped before parsing. Raises ValueError with a message
    fit to show, never the key itself.
    """
    if httpx is None:
        raise ValueError("this server is missing the httpx and cryptography packages push needs")
    text = (raw or "").strip()[:_APNS_KEY_MAX]
    if text.startswith("/"):
        path = _apns_key_path(text)
        if path is None:
            raise ValueError("put the key file in /data (or /run/secrets) and give its full path")
        try:
            with open(path, encoding="utf-8") as fh:
                text = fh.read(_APNS_KEY_MAX)
        except (OSError, UnicodeDecodeError):
            raise ValueError("that file can't be read") from None
    # Plain string search: a regex here is quadratic on text with many BEGIN lines.
    start = text.find(_PEM_BEGIN)
    end = text.find(_PEM_END, start + len(_PEM_BEGIN)) if start >= 0 else -1
    if end < 0:
        raise ValueError("paste the whole .p8 file, from -----BEGIN PRIVATE KEY----- to the END line")
    body = "".join(text[start + len(_PEM_BEGIN):end].split())
    pem = _PEM_BEGIN + "\n" + "\n".join(body[i:i + 64] for i in range(0, len(body), 64)) + "\n" + _PEM_END + "\n"
    try:
        key = _crypto_serialization.load_pem_private_key(pem.encode("ascii"), password=None)
    except (ValueError, TypeError, UnicodeEncodeError):
        raise ValueError("that isn't a valid APNs key") from None
    if not isinstance(key, _crypto_ec.EllipticCurvePrivateKey) or key.curve.name != "secp256r1":
        raise ValueError("that isn't an APNs key (it should be an ES256 / P-256 key)")
    return key


def push_configured() -> bool:
    """True when this server can send iPhone pushes."""
    return bool(httpx is not None and APNS_KEY_ID and APNS_TEAM_ID and APNS_AUTH_KEY and APNS_TOPIC)


def _b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


def _apns_jwt(key, key_id: str, team_id: str, issued_at: int) -> str:
    """An ES256 provider token: JOSE wants the raw r||s signature, not DER."""
    header = _b64url(json.dumps({"alg": "ES256", "kid": key_id}, separators=(",", ":")).encode())
    claims = _b64url(json.dumps({"iss": team_id, "iat": issued_at}, separators=(",", ":")).encode())
    signing_input = f"{header}.{claims}".encode("ascii")
    r, s = _decode_dss_signature(key.sign(signing_input, _crypto_ec.ECDSA(_crypto_hashes.SHA256())))
    return f"{header}.{claims}.{_b64url(r.to_bytes(32, 'big') + s.to_bytes(32, 'big'))}"


class ApnsSender:
    """Sends pushes over one reused HTTP/2 connection, as Apple asks."""

    def __init__(self):
        self._lock = threading.Lock()
        self._client = None
        self._token = None          # (config it was made for, issued_at, jwt)
        self.transport = None       # tests swap in an httpx.MockTransport

    def _provider_token(self) -> str:
        config = (APNS_KEY_ID, APNS_TEAM_ID, APNS_AUTH_KEY)
        now = int(time.time())
        if not self._token or self._token[0] != config or now - self._token[1] > APNS_TOKEN_LIFETIME:
            key = _load_apns_key(APNS_AUTH_KEY)
            self._token = (config, now, _apns_jwt(key, APNS_KEY_ID, APNS_TEAM_ID, now))
        return self._token[2]

    def forget_token(self):
        with self._lock:
            self._token = None

    def send(self, device_token: str, env: str, payload: dict, collapse_id: str = "") -> tuple:
        """Returns (status_code, reason). status 0 means Apple wasn't reached."""
        with self._lock:
            try:
                jwt = self._provider_token()
            except ValueError as exc:
                log.error("[PUSH] APNs key problem: %s", exc)
                return 0, "BadKey"
            if self._client is None:
                self._client = httpx.Client(http2=True, timeout=15, transport=self.transport)
            headers = {"authorization": f"bearer {jwt}", "apns-topic": APNS_TOPIC,
                       "apns-push-type": "alert", "apns-priority": "10"}
            if collapse_id:
                headers["apns-collapse-id"] = collapse_id[:64]
            url = f"{APNS_HOSTS.get(env, APNS_HOSTS['production'])}/3/device/{device_token}"
            try:
                r = self._client.post(url, headers=headers, content=json.dumps(payload).encode("utf-8"))
            except Exception as exc:
                log.error("[PUSH] Couldn't reach APNs: %s", exc)
                try:
                    self._client.close()
                except Exception:
                    pass
                self._client = None
                return 0, "Unreachable"
        reason = ""
        if r.status_code != 200:
            try:
                reason = str(r.json().get("reason", ""))[:64]
            except ValueError:
                reason = ""
        return r.status_code, reason


apns = ApnsSender()

# APNs reasons that mean the device token will never work again.
_APNS_DEAD_TOKEN = {"BadDeviceToken", "Unregistered", "DeviceTokenNotForTopic", "ExpiredToken"}


def _push(device_id: int, device_token: str, env: str, payload: dict, collapse_id: str = "") -> tuple:
    """Send one push and act on Apple's answer. Returns (status, reason)."""
    status, reason = apns.send(device_token, env, payload, collapse_id)
    if status == 200:
        return status, reason
    if status == 410 or reason in _APNS_DEAD_TOKEN:
        api_tokens.clear_push(push_token=device_token)
        log.info("[PUSH] Device #%d's notification token is no longer valid (%s); removed it",
                 device_id, reason or status)
    elif reason in ("InvalidProviderToken", "ExpiredProviderToken"):
        apns.forget_token()
        log.error("[PUSH] Apple refused the APNs key (%s): check APNS_KEY_ID, APNS_TEAM_ID and the key", reason)
    elif status:
        log.warning("[PUSH] APNs answered %d %s for device #%d", status, reason, device_id)
    return status, reason


def _push_failure_payload(entry: dict) -> dict:
    folder = (entry.get("path") or "").rstrip("/").rsplit("/", 1)[-1] or entry.get("path") or "a folder"
    display, _eps, _rich = _parse_episode_field(entry.get("episode", ""))
    what = f"{folder} · {display}" if display else folder
    error = (entry.get("error") or "").strip()
    body = f"{what}: {error[:180]}" if error else what
    return {"aps": {"alert": {"title": f"{entry.get('label') or 'Sync'} sync failed", "body": body},
                    "sound": "default", "category": "SYNC_FAILED", "thread-id": "sync-failures"},
            "history_id": entry.get("id") or 0}


def push_sync_failure(entry: dict) -> None:
    """Push a failed sync to every iPhone that registered for alerts."""
    if not push_configured():
        return
    payload = _push_failure_payload(entry)
    for device_id, device_token, env in api_tokens.push_targets():
        _push(device_id, device_token, env, payload, collapse_id=f"sync-{entry.get('id') or ''}")


class _LoginThrottle:
    """Refuse further sign-in attempts from an address after repeated failures.

    Keyed on the connecting address: X-Forwarded-For can't be trusted, so
    behind a reverse proxy all clients share one bucket, and an attack can
    lock the app out for the window. That's the cheaper failure.
    """
    def __init__(self, limit: int = 10, window_s: int = 600):
        self.limit, self.window = limit, window_s
        self._fails: dict = {}
        self._lock = threading.Lock()

    def _recent(self, key: str) -> list:
        cutoff = time.monotonic() - self.window
        recent = [t for t in self._fails.get(key, []) if t > cutoff]
        self._fails[key] = recent
        return recent

    def blocked_for(self, key: str) -> int:
        """Seconds until another attempt is allowed, or 0."""
        with self._lock:
            recent = self._recent(key)
            if len(recent) < self.limit:
                return 0
            return max(1, int(recent[0] + self.window - time.monotonic()))

    def failed(self, key: str):
        with self._lock:
            self._recent(key).append(time.monotonic())
            if len(self._fails) > 1000:               # bounded: drop the stalest keys
                for k in sorted(self._fails, key=lambda k: max(self._fails[k] or [0]))[:500]:
                    self._fails.pop(k, None)

    def succeeded(self, key: str):
        with self._lock:
            self._fails.pop(key, None)


_app_login_throttle = _LoginThrottle()

# Plex sign-in from the app: the web flow binds a PIN to the browser session,
# which the app doesn't have, so the PIN is bound to a secret only the app
# that started it holds. pin id -> (sha256(secret), expiry)
_app_plex_pins: dict = {}
_app_plex_pins_lock = threading.Lock()

api_v1 = Blueprint("api_v1", __name__, url_prefix="/api/v1")


def _api_error(http_status: int, message: str, **extra):
    return jsonify({"error": message, **extra}), http_status


def requires_token(f):
    """Bearer-token auth for /api/v1. Never falls back to the session cookie."""
    @wraps(f)
    def decorated(*args, **kwargs):
        scheme, _, token = request.headers.get("Authorization", "").partition(" ")
        if scheme.lower() != "bearer" or not token.strip():
            return _api_error(401, "Sign in required")
        row = api_tokens.verify(token.strip(), request.remote_addr or "")
        if not row:
            return _api_error(401, "This device has been signed out. Sign in again.")
        flask_g.app_device = row
        return f(*args, **kwargs)
    return decorated


def _issue_app_token(device_name: str) -> dict:
    token_id, token = api_tokens.create(device_name)
    log.info("[APP] Signed in: %s (device #%d)", (device_name or "App device")[:100], token_id)
    return {"token": token, "device_id": token_id}


@api_v1.route("/info", methods=["GET"])
def v1_info():
    """Unauthenticated: lets the app confirm it found this server."""
    return jsonify({"app": "media-servarr-sync", "api_version": 1,
                    "plex_sign_in": bool(PLEX_TOKEN), "push": push_configured()})


@api_v1.route("/auth/login", methods=["POST"])
def v1_login():
    data = request.get_json(silent=True) or {}
    key = request.remote_addr or ""
    wait = _app_login_throttle.blocked_for(key)
    if wait:
        resp = jsonify({"error": f"Too many failed sign-ins. Try again in {math.ceil(wait / 60)} min."})
        resp.headers["Retry-After"] = str(wait)
        return resp, 429
    username = str(data.get("username", "")).strip()
    password = str(data.get("password", ""))
    user_ok = text_equal(username, MANUAL_USER)        # both always run: constant time
    pass_ok = check_admin_password(password)
    if not (user_ok and pass_ok):
        _app_login_throttle.failed(key)
        log.warning("[APP] Failed sign-in from %s", key or "unknown address")
        return _api_error(401, "Invalid username or password")
    _app_login_throttle.succeeded(key)
    return jsonify(_issue_app_token(str(data.get("device_name", ""))))


@api_v1.route("/auth/plex/start", methods=["POST"])
def v1_plex_start():
    """Start Plex sign-in. Only for a server that already has its Plex account
    — unlike the web flow, the app never bootstraps PLEX_TOKEN."""
    if not PLEX_TOKEN:
        return _api_error(409, "This server isn't connected to Plex yet. "
                               "Sign in with your username and password.")
    pin, error = _create_plex_pin()
    if error:
        return error
    pin_id, auth_url = pin
    secret = _secrets.token_urlsafe(24)
    with _app_plex_pins_lock:
        now = time.monotonic()
        for pid in [k for k, (_, exp) in _app_plex_pins.items() if exp < now]:
            _app_plex_pins.pop(pid, None)
        if len(_app_plex_pins) > 200:
            return _api_error(503, "Too many sign-ins in progress. Try again shortly.")
        _app_plex_pins[str(pin_id)] = (hashlib.sha256(secret.encode()).hexdigest(), now + 900)
    return jsonify({"id": pin_id, "auth_url": auth_url, "poll_secret": secret})


@api_v1.route("/auth/plex/poll", methods=["POST"])
def v1_plex_poll():
    data = request.get_json(silent=True) or {}
    pin_id = str(data.get("id", "")).strip()
    secret = str(data.get("poll_secret", ""))
    with _app_plex_pins_lock:
        entry = _app_plex_pins.get(pin_id)
    if not entry or entry[1] < time.monotonic() or not _secrets.compare_digest(
            entry[0], hashlib.sha256(secret.encode()).hexdigest()):
        return _api_error(403, "Unknown or expired sign-in request")
    new_token, error = _poll_plex_pin(pin_id)
    if error:
        return error
    if not new_token:
        return jsonify({"authenticated": False})
    with _app_plex_pins_lock:
        _app_plex_pins.pop(pin_id, None)        # single use
    try:
        if MyPlexAccount(token=new_token).uuid != MyPlexAccount(token=PLEX_TOKEN).uuid:
            log.warning("[APP] Plex sign-in from a different account was rejected")
            return _api_error(403, "This Plex account doesn't match the server owner")
    except Exception as exc:
        log.error("[APP] Failed to verify Plex account: %s", exc)
        return _api_error(502, "Could not verify the Plex account")
    return jsonify({"authenticated": True, **_issue_app_token(str(data.get("device_name", "")))})


@api_v1.route("/auth/logout", methods=["POST"])
@requires_token
def v1_logout():
    api_tokens.revoke(flask_g.app_device["id"])
    log.info("[APP] Signed out: %s (device #%d)", flask_g.app_device["name"], flask_g.app_device["id"])
    return jsonify({"status": "ok"})


_PUSH_TOKEN = re.compile(r"[0-9a-fA-F]{32,200}")
# Plain words for the APNs refusals worth explaining.
_APNS_REASON_TEXT = {
    "BadDeviceToken": "this phone's token is for the other APNs environment. Xcode builds use sandbox, TestFlight uses production",
    "DeviceTokenNotForTopic": "the App Bundle ID in Settings → iPhone Push doesn't match the app",
    "Unregistered": "the app is no longer registered on this phone",
    "InvalidProviderToken": "the APNs Key ID, Team ID or key is wrong",
    "TopicDisallowed": "the APNs key isn't allowed to send to this App Bundle ID",
}


@api_v1.route("/push/register", methods=["POST"])
@requires_token
def v1_push_register():
    """Store this device's APNs token so failed syncs are pushed to it."""
    data = request.get_json(silent=True) or {}
    token = str(data.get("token", "")).strip()
    env = str(data.get("environment", "production")).strip().lower()
    if not _PUSH_TOKEN.fullmatch(token):
        return _api_error(400, "token must be the device's APNs token in hex")
    if env not in APNS_HOSTS:
        return _api_error(400, "environment must be production or sandbox")
    api_tokens.set_push(flask_g.app_device["id"], token.lower(), env)
    log.info("[PUSH] %s registered for failure alerts (%s)", flask_g.app_device["name"], env)
    return jsonify({"status": "ok", "push": push_configured()})


@api_v1.route("/push/unregister", methods=["POST"])
@requires_token
def v1_push_unregister():
    api_tokens.clear_push(token_id=flask_g.app_device["id"])
    return jsonify({"status": "ok"})


@api_v1.route("/push/test", methods=["POST"])
@requires_token
def v1_push_test():
    """Send this device a test push, so the APNs setup can be checked from the app."""
    if not push_configured():
        return _api_error(409, "Push isn't set up on this server yet. Add the APNs key under Settings → iPhone Push.")
    target = api_tokens.push_target(flask_g.app_device["id"])
    if not target:
        return _api_error(409, "This device hasn't registered for notifications. Turn on failure alerts first.")
    status, reason = _push(flask_g.app_device["id"], target[0], target[1], {
        "aps": {"alert": {"title": "Test notification",
                          "body": "Failure alerts from Media Servarr Sync will arrive like this."},
                "sound": "default"}})
    if status == 200:
        return jsonify({"status": "ok", "message": "Test notification sent"})
    if status == 0:
        return _api_error(502, "Couldn't reach Apple's push service. Check the server's internet connection."
                          if reason == "Unreachable" else
                          "The APNs key couldn't be used. Check it in Settings → iPhone Push.")
    return _api_error(502, f"Apple refused the notification: {_APNS_REASON_TEXT.get(reason, reason or f'HTTP {status}')}.")


def _history_item_json(item: dict, retrying: set, auto_pending: dict = None) -> dict:
    display, ep_list, rich = _parse_episode_field(item.get("episode", ""))
    if rich:
        episodes = [{"file": e.get("f", ""), "quality": e.get("q", ""), "formats": e.get("cf") or []}
                    for e in ep_list if isinstance(e, dict)]
    elif ep_list:
        episodes = [{"file": e, "quality": "", "formats": []} for e in ep_list if isinstance(e, str)]
    elif display and not re.fullmatch(r"\d+ episodes?", display):
        episodes = [{"file": display, "quality": "", "formats": []}]
    else:
        episodes = []
    try:
        formats = json.loads(item.get("custom_formats") or "[]")
    except (json.JSONDecodeError, ValueError):
        formats = []
    root = item.get("retry_of") or item.get("id")
    return {
        "id": item["id"], "ts": item["ts"], "label": item["label"], "path": item["path"],
        "status": item["status"], "error": item.get("error") or "",
        "duration_s": item.get("duration_s") or 0,
        "episode_display": display, "episodes": episodes,
        "quality": item.get("quality") or "", "quality_profile": item.get("quality_profile") or "",
        "custom_formats": formats if isinstance(formats, list) else [],
        "retry_of": item.get("retry_of") or 0,
        "retry_status": item.get("retry_status"),
        "retrying": root in retrying,
        "auto_retry": bool(item.get("auto_retry")),
        # When the auto-retry scheduler will retry this failure, or null.
        "auto_retry_at": _iso(auto_pending[item["id"]][0]) if auto_pending and item["id"] in auto_pending else None,
    }


@api_v1.route("/history", methods=["GET"])
@requires_token
def v1_history():
    status = request.args.get("status", "").strip()
    if status not in ("ok", "error", ""):
        status = ""
    filters = dict(search=request.args.get("q", "").strip(), status_filter=status,
                   quality_filter=request.args.get("quality", "").strip(),
                   profile_filter=request.args.get("profile", "").strip(),
                   after_id=safe_int(request.args.get("after_id", 0), 0, minimum=0))
    per_page = safe_int(request.args.get("per_page", 25), 25, minimum=1, maximum=100)
    page = safe_int(request.args.get("page", 1), 1, minimum=1)
    rows = history.get_recent(limit=per_page, offset=(page - 1) * per_page, **filters)
    total = history.count(**filters)
    with _in_flight_lock:
        retrying = {t.retry_of for t in _in_flight.values() if t.retry_of}
    auto_pending = _auto_retry_pending()
    return jsonify({"items": [_history_item_json(r, retrying, auto_pending) for r in rows],
                    "page": page, "per_page": per_page, "total": total,
                    "total_pages": (total + per_page - 1) // per_page,
                    "retention_days": HISTORY_DAYS})


@api_v1.route("/history/<int:entry_id>/retry", methods=["POST"])
@requires_token
def v1_retry(entry_id):
    return api_retry_sync.__wrapped__(entry_id)


@api_v1.route("/scan", methods=["POST"])
@requires_token
def v1_scan():
    """Queue a scan of one folder, like the Sync tab's Trigger path scan."""
    raw_path = str((request.get_json(silent=True) or {}).get("path", "")).strip()
    if not raw_path:
        return _api_error(400, "No path provided")
    result, _ = enqueue_sync(raw_path, "MANUAL")
    status = result.get("status")
    messages = {"queued": "Scan queued",
                "deduplicated": "Already in the queue",
                "deferred": "Recently synced; the scan will run when the cooldown ends"}
    if status in messages:
        return jsonify({"status": status, "message": messages[status]})
    return _api_error(422, f"Can't scan: {result.get('reason', 'unknown error')}", status=status)


@api_v1.route("/libraries", methods=["GET"])
@requires_token
def v1_libraries():
    return api_libraries.__wrapped__()


@api_v1.route("/libraries/<section_id>/scan", methods=["POST"])
@requires_token
def v1_scan_library(section_id):
    if not re.fullmatch(r"\d+", section_id):
        return _api_error(404, "Unknown library")
    plex_instance = get_plex()
    if not plex_instance:
        return _api_error(503, "Plex not connected")
    try:
        library = plex_instance.library.sectionByID(int(section_id))
        library.update()
        log.info("[APP] Full scan triggered for library '%s' (section %s)", library.title, section_id)
        return jsonify({"status": "ok", "library": library.title})
    except Exception as exc:
        log.error("[APP] Full scan error for section %s: %s", section_id, exc)
        return _api_error(500, "Failed to trigger the scan")


@api_v1.route("/sessions", methods=["GET"])
@requires_token
def v1_sessions():
    return api_sessions.__wrapped__()


@api_v1.route("/server-stats", methods=["GET"])
@requires_token
def v1_server_stats():
    return api_server_stats.__wrapped__()


@api_v1.route("/stats", methods=["GET"])
@requires_token
def v1_stats():
    return api_stats()


@api_v1.route("/thumb", methods=["GET"])
@requires_token
def v1_thumb():
    resp = make_response(api_thumb.__wrapped__())
    if resp.status_code == 200:
        # The web copy says `public`, which would let a shared cache store an
        # Authorization-bearing response and serve it to anyone.
        resp.headers["Cache-Control"] = "private, max-age=3600"
    return resp


def _iso(ts):
    return datetime.fromtimestamp(ts, timezone.utc).isoformat(timespec="seconds") if ts else None


def _invite_json(inv: dict) -> dict:
    return {
        "id": inv["id"], "token": inv["token"], "url": invite_url(inv["token"]),
        "label": inv.get("label") or "",
        "section_ids": [str(s) for s in inv.get("section_ids", [])],
        "section_names": inv.get("section_names", []),
        "allow_sync": bool(inv.get("allow_sync")), "allow_channels": bool(inv.get("allow_channels")),
        "home_user": bool(inv.get("home_user")),
        "duration_days": inv.get("duration_days") or 0,
        "max_uses": inv.get("max_uses") or 0, "uses": inv.get("uses") or 0,
        "created_at": _iso(inv.get("created_at")), "link_expires_at": _iso(inv.get("link_expires_at")),
        "state": inv["state"],
        "grants": [{
            "id": g["id"], "plex_username": g["plex_username"],
            "accepted_at": _iso(g["accepted_at"]), "access_expires_at": _iso(g.get("access_expires_at")),
            "revoked": bool(g.get("revoked")),
        } for g in inv.get("grants", [])],
    }


def _parse_invite_body(data: dict) -> tuple:
    """Check a create-invite body. Returns (fields, "") or (None, reason).

    The reason is a fixed phrase rather than an exception's text, so nothing
    from a traceback can reach the response (CodeQL py/stack-trace-exposure).
    """
    label = data.get("label", "")
    if not isinstance(label, str) or len(label.strip()) > 100:
        return None, "label must be text of at most 100 characters"
    sections = data.get("section_ids", [])
    if not isinstance(sections, list) or not all(re.fullmatch(r"\d+", str(s)) for s in sections):
        return None, "section_ids must be a list of library ids"
    fields = {"label": label.strip(), "section_ids": [str(s) for s in sections]}
    for key, default in (("allow_sync", False), ("allow_channels", True), ("home_user", False)):
        v = data.get(key, default)
        if not isinstance(v, bool):
            return None, f"{key} must be true or false"
        fields[key] = v
    for key, default, maximum in (("duration_days", 0, 3650), ("max_uses", 1, 1000),
                                  ("link_expires_days", 7, 3650)):
        v = data.get(key, default)
        if isinstance(v, bool) or not isinstance(v, int) or not 0 <= v <= maximum:
            return None, f"{key} must be a whole number from 0 to {maximum}"
        fields[key] = v
    return fields, ""


@api_v1.route("/invites", methods=["GET"])
@requires_token
def v1_invites():
    libraries, plex_error = _plex_libraries()
    if plex_error:
        log.warning("[APP] Couldn't list Plex libraries for invites: %s", plex_error)
    return jsonify({"invites": [_invite_json(i) for i in _invites_with_grants(libraries)],
                    "public_url": PUBLIC_URL or None,
                    # The exception text stays in the log.
                    "plex_error": "Couldn't read the Plex library list" if plex_error else None})


@api_v1.route("/invites", methods=["POST"])
@requires_token
def v1_create_invite():
    """The web form's fields as JSON, with the same defaults."""
    data = request.get_json(silent=True)
    if not isinstance(data, dict):
        return _api_error(400, "Send the invite as a JSON object")
    f, problem = _parse_invite_body(data)
    if f is None:
        return _api_error(400, problem)
    token = invite_db.create(f["label"], f["section_ids"], f["allow_sync"],
                             f["allow_channels"], f["home_user"],
                             f["duration_days"], f["max_uses"], f["link_expires_days"])
    log.info("[APP] Invite created by %s: %s", flask_g.app_device["name"], f["label"] or "(unlabeled)")
    libraries, _ = _plex_libraries()
    created = next(i for i in _invites_with_grants(libraries) if i["token"] == token)
    return jsonify({"invite": _invite_json(created)}), 201


@api_v1.route("/invites/<token>/revoke", methods=["POST"])
@requires_token
def v1_revoke_invite(token):
    if not invite_db.get(token):
        return _api_error(404, "No such invite")
    invite_db.revoke_invite(token)
    return jsonify({"status": "ok"})


@api_v1.route("/invites/grants/<int:grant_id>/revoke", methods=["POST"])
@requires_token
def v1_revoke_grant(grant_id):
    plex_error = _revoke_grant(grant_id)
    if plex_error is None:
        return _api_error(404, "No such user")
    if plex_error:
        return jsonify({"status": "ok",
                        "warning": f"Marked as revoked, but removing them from Plex failed: {plex_error}. "
                                   "See the server log."})
    return jsonify({"status": "ok"})


csrf.exempt(api_v1)
app.register_blueprint(api_v1)


if __name__ == '__main__':
    signal.signal(signal.SIGTERM, _handle_shutdown)
    signal.signal(signal.SIGINT, _handle_shutdown)

    # Suppress werkzeug's "Running on ..." banner lines
    logging.getLogger('werkzeug').setLevel(logging.ERROR)

    log.info("=== Media Servarr Sync starting ===")
    log.info("Rclone integration: %s", "ENABLED" if USE_RCLONE else "DISABLED (set USE_RCLONE=true to enable)")
    log.info("Sonarr API: %s", SONARR_URL if SONARR_URL and SONARR_API_KEY else "NOT CONFIGURED (set SONARR_URL + SONARR_API_KEY for quality-profile badges)")
    log.info("Radarr API: %s", RADARR_URL if RADARR_URL and RADARR_API_KEY else "NOT CONFIGURED (set RADARR_URL + RADARR_API_KEY for quality-profile badges)")
    log.info("Auto retry: %s", f"on, {AUTO_RETRY_DELAY}s after a failure, up to {AUTO_RETRY_ATTEMPTS} times"
             if AUTO_RETRY else "off (set AUTO_RETRY=true to retry failed syncs automatically)")
    _log_env()

    worker_thread = threading.Thread(target=sync_worker, daemon=True, name="sync-worker")
    worker_thread.start()

    cf_thread = threading.Thread(target=custom_format_refresh_scheduler, daemon=True, name="cf-scheduler")
    cf_thread.start()

    invite_thread = threading.Thread(target=invite_expiry_scheduler, daemon=True, name="invite-expiry")
    invite_thread.start()

    auto_retry_thread = threading.Thread(target=auto_retry_scheduler, daemon=True, name="auto-retry")
    auto_retry_thread.start()

    log.info("Webhook receiver active on port %d", PORT)
    # By default waitress deletes every X-Forwarded-* header it doesn't trust,
    # which would leave SESSION_COOKIE_SECURE=auto blind behind a reverse
    # proxy. Keep the headers but trust none of them: request_is_https() reads
    # X-Forwarded-Proto for the cookie flag only. Do NOT switch to
    # trusted_proxy="*" with x-forwarded-proto — that rewrites wsgi.url_scheme,
    # flipping request.is_secure app-wide, which turns on Flask-WTF's strict
    # Referer check and fails every POST (login included) behind proxies that
    # rewrite Host, as nginx does by default.
    serve(app, host='0.0.0.0', port=PORT, asyncore_use_poll=True,
          clear_untrusted_proxy_headers=False)
