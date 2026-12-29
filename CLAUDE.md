# CLAUDE.md

## Project Overview

**Media Servarr Sync** — A lightweight Flask webhook receiver that listens for Sonarr/Radarr events and triggers targeted Plex library scans on only the affected folder, rather than a full library refresh. Optionally integrates with rclone VFS to clear cache before scanning.

Flow: `Sonarr/Radarr → webhook → [rclone vfs/forget + vfs/refresh] → Plex partial scan`

## Running the App

```bash
# Recommended: Docker Compose
docker compose up -d

# Python directly (port 5000 by default)
python media-servarr-sync.py
```

Copy `.env.example` to `.env` and fill in values before running.

## Key Environment Variables

| Variable | Required | Default | Purpose |
|---|---|---|---|
| `PLEX_URL` | yes | `http://127.0.0.1:32400` | Plex server address |
| `PLEX_TOKEN` | yes | — | Plex auth token |
| `SECRET_KEY` | yes | — | Session cookie signing key |
| `SESSION_COOKIE_SECURE` | no | `auto` | Session cookie `Secure` flag: `auto` (when served over HTTPS), `always`, or `off` |
| `SECTION_MAPPING` | yes | — | JSON: path prefix → Plex section ID |
| `SONARR_URL` / `SONARR_API_KEY` | no | — | Enables quality profile lookups |
| `RADARR_URL` / `RADARR_API_KEY` | no | — | Enables quality profile lookups |
| `WEBHOOK_DELAY` | no | `30s` | Wait before scanning (e.g. `30s`, `5m`) |
| `AUTO_RETRY` / `AUTO_RETRY_DELAY` / `AUTO_RETRY_ATTEMPTS` | no | `false` / `15m` / `3` | Retry failed syncs automatically, this long after the failure (≥ 1m), up to this many times (1–10) |
| `USE_RCLONE` | no | `false` | Enable rclone VFS cache clearing |
| `TZ` | no | `UTC` | IANA timezone name |
| `NOTIFY_URLS` | no | — | Notification targets, comma/newline separated — any Apprise URL, or a plain JSON webhook |
| `NOTIFY_ON` | no | `error` | Which results to send: `error`, `all`, or `off` |
| `NOTIFY_MENTION` | no | — | Who to tag: `@everyone`, `@here`, `user:<id>`, `role:<id>` or literal text |
| `NOTIFY_MENTION_ON` | no | `error` | When to attach the tag: `error` or `all` |
| `NOTIFIARR_DELIVERY` | no | `apprise` | `notifiarr://` targets: `apprise` or `direct` (straight to Notifiarr's API) |
| `NOTIFIARR_MENTION_EMOJI` | no | — | Text before the tag with `direct` Notifiarr delivery; blank for none |
| `ONBOARD_WIKI_URL` | no | — | Link to setup/wiki shown on invite onboard page |
| `ONBOARD_REQUEST_URL` | no | — | Link to content request site shown on invite onboard page |
| `PUBLIC_URL` | no | — | Base for invite links (web and app); unset uses the request's own address |
| `APNS_KEY_ID` / `APNS_TEAM_ID` / `APNS_AUTH_KEY` | no | — | APNs key for iPhone failure pushes; the key is the `.p8` text or a path to it |
| `APNS_TOPIC` | no | `io.github.johnfawkes.mediaservarrsync` | iPhone app bundle ID the pushes are addressed to |

Full reference in README.md.

## Project Structure

```
media-servarr-sync.py   Main application (Flask app + worker thread)
requirements.txt        Python dependencies
Dockerfile              Python 3.14-slim image, non-root appuser (uid 1000)
compose.yaml            Docker Compose config
.env.example            Environment variable template
templates/
  login.html            Login page
  onboarding.html        First-run setup wizard (admin password + connect Plex), shown instead of login.html until PLEX_TOKEN is configured
  settings.html          Settings page — view/edit config, Plex server discovery, grab-token button
  manual_ui.html        Outer shell (header, PJAX script, nav); also serves the Sync tab page-content,
                        which includes Now Playing (active Plex streams + geolocation maps),
                        Server Stats, and the full-library-scan picker
  stats.html            Stats tab: sync totals and queue from _stats_payload(), polled from /api/stats
  invites.html          Invite management page (create / revoke invite links and grants)
  invite_onboard.html   Public invite acceptance flow (/invite/<token> and /invite/<token>/accept) — unrelated to onboarding.html, which is the admin first-run setup
android/                Companion Android app (Kotlin + Jetpack Compose), its own Gradle build
  gradle/libs.versions.toml               Dependency versions (Renovate updates them)
  app/src/main/java/io/github/johnfawkes/mediaservarrsync/
    data/               Retrofit API (ServarrApi), models, Repository, SessionStore (DataStore; token encrypted by TokenCipher)
    work/               Failure alerts: FailureCheckWorker (WorkManager), notifications, RetryReceiver
    update/             Settings → App updates: UpdateChecker (GitHub releases), SystemApkDownloads (DownloadManager + installer), UpdateViewModel
    ui/                 Compose screens: login, history, nowplaying, server, scan, invites, settings
  app/src/test/         JVM tests (Robolectric, MockWebServer, Roborazzi screenshots); resources/fixtures/ is real /api/v1 output
.github/workflows/android.yml   Lint, test and build on android/ changes; builds, signs and attaches the release APK
ios/                    Companion iPhone app (SwiftUI, iOS 17+)
  project.yml           XcodeGen spec; the .xcodeproj, Info.plist and entitlements are generated, not committed
  ServarrKit/           Swift package: models, APIClient, @Observable screen models; `swift test` (also on Linux)
    Tests/ServarrKitTests/Fixtures/   Real /api/v1 output, copied from the Android fixtures
  ServarrSync/App/      App entry, AppDelegate (push, Retry action), Keychain session store, theme
  ServarrSync/Screens/  Login, History, Now Playing, Server, Scan, Invites, Settings
.github/workflows/ios.yml   ServarrKit tests + simulator build on ios/ changes; archives and uploads to TestFlight for releases
```

## Key Internals

- **Cache headers** — an `after_request` hook (`_no_store_by_default`) stamps `no-store, no-cache, must-revalidate, private` on any response that didn't set its own `Cache-Control`. Without it a caching reverse proxy stores authenticated pages and replays them after logout (and to anonymous visitors). Handlers that *want* caching — `/api/thumb`, `/api/maptile`, static files — set `Cache-Control` themselves and are skipped, so never remove those explicit headers assuming the default is harmless
- **Session cookie `Secure` flag** — `_SessionInterface.get_cookie_secure()` decides it per request from `SESSION_COOKIE_SECURE`; `auto` uses `request_is_https()`, which also reads `X-Forwarded-Proto`. Waitress deletes untrusted `X-Forwarded-*` headers by default, so `serve()` passes `clear_untrusted_proxy_headers=False` — the headers arrive but nothing trusts them, and `wsgi.url_scheme` stays as the transport saw it. Never "fix" this with waitress `trusted_proxy`: that makes `request.is_secure` true app-wide, which enables Flask-WTF's strict Referer check (`WTF_CSRF_SSL_STRICT`) and fails every POST, login included, behind proxies that rewrite `Host` (nginx's default). `_validate_setting()` refuses `always` when the request itself isn't HTTPS, since saving it would end the admin's session on the spot
- **`SyncTask`** — dataclass for a queued scan task
- **`SyncHistory`** — SQLite3 history at `/data/history.db`; handles dedup and cooldown
- **Retrying a failed sync** — `POST /api/history/<id>/retry` (the Sync tab's ↻ Retry button, CSRF token in an `X-CSRFToken` header) re-queues the row through `enqueue_sync(..., retry_of=id)`. History `path` is the *mapped* folder, so rows also store `raw_path` (what Sonarr/Radarr sent): retry from `raw_path` so PATH_REPLACEMENTS / RCLONE_PATH_REPLACEMENTS / section lookup run exactly as the first time — never feed `path` back through the mapping, which can rewrite it again (`/data` → `/data/media`). Rows from before `raw_path` existed retry with `premapped=True` (folder used as-is, no rclone path), which is refused when `USE_RCLONE` is on. `retry_of` skips `SYNC_COOLDOWN` (a failure sets it too) and `WEBHOOK_DELAY`. `retry_of` always holds the chain's *original* failure (retrying a retry passes its `retry_of` on), so `get_recent()`'s `retry_status` — the status of the latest later row in that chain, indexed by `idx_retry_of` — lets the original show `✓ fixed by retry` / `✗ retry failed`; the query also matches a direct link because v0.29.0 pointed `retry_of` at whichever row was clicked. The click handler is delegated from `document` in `page-init` behind `window.__retryBound`, so it survives the history auto-refresh and PJAX
- **Auto retry** — `auto_retry_scheduler()` runs `auto_retry_pass()` every 30 s. What's due comes from the history, not memory, so a restart loses nothing: `SyncHistory.auto_retry_pending()` returns each failed row that is the latest of its retry chain, has no later `ok` row for the same `path`, has had fewer than `AUTO_RETRY_ATTEMPTS` automatic retries (rows with `auto_retry = 1` and `retry_of` = the chain's root), and fell due (`created_at + AUTO_RETRY_DELAY`) within `AUTO_RETRY_WINDOW` (a day), with its due time and attempt number. The pass skips a chain whose retry is in flight or whose folder is in `_in_flight`, then queues it through `_queue_retry(entry, auto=True)`, the same helper as the ↻ Retry route, so `raw_path`, `retry_of` and the rclone refusal behave identically. A row it can't queue (unmapped now, or rclone without `raw_path`) goes in `_auto_retry_given_up` so it isn't logged every pass. Manual retries don't count as attempts. The Sync tab's `auto_retry_label` and the app API's `auto_retry` / `auto_retry_at` come from the same pending map. `AUTO_RETRY_DELAY` below 1 m and attempts outside 1–10 are refused by `_validate_setting()` and clamped by `load_config()`, which must not raise
- **`SettingsStore`** — SQLite3 key/value store at `/data/settings.db`. `load_config()` resolves each config value as env var → DB setting → default, and is re-run after a Settings page save to hot-reload without a restart. Fields pinned by an env var are locked (read-only) in the Settings UI.
- **Background worker** (`sync_worker`) — drains the queue with configurable `WEBHOOK_DELAY`. After a scan, `_analyze_imported()` asks Plex to analyze only what was imported, once, outside the scan's retry loop, and never fails the sync. Don't call `analyze()` on the item `_find_plex_item()` returns for TV: that's the whole show, and Plex then analyzes every episode, which on a long series outlasts `PLEX_TIMEOUT`; it used to fail a sync that had worked and rescan the folder twice more
- **Notifications** — `notify_sync_result()` is called from `sync_worker` with the same dict written to history. It honours `NOTIFY_ON` and dispatches `send_notification()` on a daemon thread so webhook latency never blocks a scan. `send_notification()` splits `NOTIFY_URLS` via `parse_notify_urls()` and delivers each target independently, returning ok if *any* succeeded. Per target: `_send_via_apprise()` first (Apprise covers 100+ services and also parses raw Discord/Slack/ntfy webhook URLs); it returns `handled=False` for anything Apprise can't parse, which falls through to `_send_via_http()` — that path keeps `_notify_provider()` / `_notification_payload()` for bare Gotify URLs and generic structured-JSON webhooks, and is the whole path when `apprise` isn't installed (the import is optional). A `notifiarr://` target skips both when `NOTIFIARR_DELIVERY=direct` (or Apprise isn't installed): `send_via_notifiarr()` POSTs the same payload Apprise builds — keep the two field-for-field identical — to the same Notifiarr endpoint, but puts `NOTIFIARR_MENTION_EMOJI` in front of the tag instead of Apprise's fixed 👉 and leaves the tag out of the embed. `parse_notifiarr_url()` accepts every URL form Apprise does, so switching modes never needs a URL change. Every target is passed through `redact_notify_url()` before it reaches a log or the UI, since these URLs embed tokens. The Apprise logger is set to CRITICAL: probing whether it handles a target logs "Unparseable URL" at ERROR for every plain webhook, which is expected here. The URL notified always comes from validated config, never a request body — the Settings form's `action=save_and_test` button saves first, then notifies
- **Mentions** — `NOTIFY_MENTION` holds a portable shorthand (`@everyone`, `@here`, `user:<id>`, `role:<id>`, or already-formatted markup). `parse_notify_mentions()` turns it into (kind, value) pairs; `render_notify_mentions()` renders them in one provider's syntax; `notify_target_provider()` identifies the provider from a URL scheme or host (`notifiarr://` is its own provider but renders in Discord syntax: Apprise's Notifiarr plugin only fills Notifiarr's `pingUser`/`pingRole` from `<@id>` / `<@&id>` found in the body, so anything else notifies nobody); `notify_mention_for()` applies the `NOTIFY_MENTION_ON` gate (test notifications always carry the tag so it can be verified). `send_notification()` renders per target and prepends it to that target's body. Two things to preserve: ids and angle-bracket markup are dropped for providers with no mention syntax, and a Discord mention that appears *only* in an embed renders but notifies nobody — the native Discord payload therefore repeats it in top-level `content`, and Apprise does the same itself
- **Settings validation** — `_validate_setting()` checks every submitted field (`json`, `int`, `duration`, `choice`, `admin_password`) *before* anything is written, so a save is all-or-nothing. `SETTINGS_CHOICES` supplies the options for `choice` fields
- **Admin password** — always go through `check_admin_password()` and `hash_admin_password()`; never compare or store `MANUAL_PASS` directly. Values saved to `settings.db` are werkzeug scrypt hashes, and `load_config()` converts a plaintext one left by an older version on first sight. `MANUAL_PASS` from the environment is the operator's file and is never rewritten, so it may be plaintext or a hash (`is_password_hash()` tells them apart) — and it's the documented way back in after a downgrade, so keep plaintext env values working. The Settings field (`kind` `admin_password`) is never pre-filled, and `_validate_setting()` returns `None` for an empty submission, meaning "keep" — without that, every Settings save would blank the password. Use `text_equal()` rather than `secrets.compare_digest` on `str`: the latter raises `TypeError` on non-ASCII, which made a non-ASCII username or password an HTTP 500
- **Companion app API (`/api/v1`)** — the `api_v1` Blueprint is CSRF-exempt because `requires_token` authenticates *only* by `Authorization: Bearer` and never falls back to the session cookie; adding a cookie fallback would make every route CSRF-able. Tokens are per device, issued by `ApiTokenStore` (`api_tokens` table in `settings.db`), stored as SHA-256 only, and never expire: a device is signed out by the app's sign-out (`/api/v1/auth/logout`) or Settings → Connected apps (`POST /settings/apps/<id>/revoke`), and changing the admin password doesn't revoke them. Where the web UI already has a JSON endpoint, the v1 route calls `view.__wrapped__` (skipping `requires_auth`) so the two can't drift, so those handlers must not read the session for anything but demo mode. `/api/v1/auth/login` is throttled per remote address by `_LoginThrottle` (10 failures in 10 min). App Plex sign-in shares `_create_plex_pin()` / `_poll_plex_pin()` with the web flow, but binds the PIN to a `poll_secret` only the app holds (`_app_plex_pins`, 15 min, single use) instead of the browser session, works only once `PLEX_TOKEN` is set (it never bootstraps it), and rejects any Plex account whose uuid isn't the server owner's. `/api/v1/thumb` replaces the web route's `public` `Cache-Control` with `private`, since the request carries a token. `SyncHistory.get_recent()` / `count()` take `after_id`, which the app's failure alerts use to fetch only newer failures. Both apps ignore unknown JSON keys, so adding response fields is safe; renaming or removing one breaks installed apps. When a response changes, refresh the fixtures in both `android/app/src/test/resources/fixtures/` and `ios/ServarrKit/Tests/ServarrKitTests/Fixtures/`
- **Android app** — `android/` is its own Gradle project: AGP 9 with built-in Kotlin, compileSdk 37.2, minSdk 26, and targetSdk deliberately held at 36 (lint's `OldTargetApi` is disabled for that). The device token is encrypted with an Android Keystore AES-GCM key before it reaches DataStore, and backups are off. `network_security_config.xml` allows cleartext and user-installed CAs on purpose, since servers are self-hosted on the LAN or behind the user's own CA. Robolectric tests run with `@Config(application = TestApplication::class)` because the real `ServarrApp` schedules WorkManager. `LiveServerTest` drives the Repository against a running server and is skipped unless `SERVARR_LIVE_URL`, `SERVARR_LIVE_USER`, `SERVARR_LIVE_PASS` and `SERVARR_LIVE_SCAN_PATH` are set; it expects Plex to be unreachable, so the scan fails and can be retried. When an `/api/v1` response changes, refresh `app/src/test/resources/fixtures/` from real server output. Releases: once `docker-publish.yml` cuts a release, its `android-apk` job calls `android.yml` with the tag (its push `paths` include `android/**` so a merge to `master` that only changes the app still cuts one; v0.32.0 had to be started by hand before that), which builds from the tag with versionCode `major*1000000 + minor*1000 + patch` and signs with the `ANDROID_KEYSTORE_*` / `ANDROID_KEY_*` secrets. Never change the signing key: Android refuses an update signed with a different one. The `dev` build type (`initWith(release)`, package suffix `.dev`, label *Servarr Sync Dev* from `src/dev/res`) is what the `dev-build` job publishes on each push to `dev` that touches `android/`: it deletes and recreates the `android-dev` pre-release (the releases API creates the tag server-side) so one download URL always serves the newest build, with versionCode = the workflow's run number. It's signed with the release key when the secrets exist and with the runner's debug key otherwise. Debug builds are signed with a fresh key on every runner, so they can't update each other; that's why the published test build isn't a debug build
- **App updates** — Settings → App updates checks GitHub straight from the phone (public repo, no token, its own OkHttp client so nothing about the server reaches GitHub). The channel follows `BuildConfig.BUILD_TYPE`: `release` takes the newest non-draft, non-prerelease release that has an `.apk` asset (releases without one, e.g. cut before the signing secrets existed, are skipped) and compares its tag with `VERSION_NAME`; `dev` reads the `android-dev` pre-release and compares the `(build N)` in its notes with `VERSION_CODE`, falling back to the commit in its title, so keep both in `android.yml`'s notes and title; `debug` doesn't check. `SystemApkDownloads` downloads with DownloadManager into `getExternalFilesDir(DIRECTORY_DOWNLOADS)` (no storage permission) and opens the installer through the `${applicationId}.updates` FileProvider (`res/xml/update_paths.xml`), which needs `REQUEST_INSTALL_PACKAGES`. `UpdateViewModel` is activity-scoped so a download keeps reporting progress across tabs. R8 keep rules for `update.**` sit beside the `data.**` ones in `proguard-rules.pro`; a new `@Serializable` or Retrofit interface elsewhere needs its own
- **iPhone push (APNs)** — iPhones can't poll in the background, so `notify_sync_result()` also calls `push_sync_failure()` on a daemon thread for every `error` result, regardless of `NOTIFY_ON`, when `push_configured()` (all of `APNS_KEY_ID`, `APNS_TEAM_ID`, `APNS_AUTH_KEY` set and `httpx` importable). `ApnsSender` keeps one HTTP/2 `httpx.Client` and an ES256 provider JWT (DER signature converted to raw r‖s) cached for 45 min, rebuilt on a config change or an `InvalidProviderToken`/`ExpiredProviderToken`. Device tokens live on the device's row in `api_tokens` (`push_token`, `push_env`: `production` for TestFlight/App Store builds, `sandbox` for Xcode builds), set by `/api/v1/push/register`; registering moves a token off any other row, signing out deletes it, and a 410 or a dead-token reason (`BadDeviceToken`, `Unregistered`, …) clears it. The payload's `aps.category` is `SYNC_FAILED` (the app's Retry action) and `history_id` is the row to retry, so `history.add()` returns the new row id and the worker stores it in the entry. The httpx/httpcore loggers are held at WARNING because their INFO lines carry the device token in the URL. `_load_apns_key()` accepts the pasted PEM (re-wrapping one whose newlines a form collapsed) or a path that `realpath` resolves inside `/data` or `/run/secrets` (CodeQL `py/path-injection`), finds the PEM markers with `str.find` rather than a regex (`py/polynomial-redos`), reads at most 16 KB, and must be a P-256 key; `/api/v1/push/test` returns only fixed phrases (CodeQL). Apple delivers only pushes signed by the team that signed the app, so a server can push only to builds of its own team
- **iPhone app** — `ios/` is an XcodeGen project (`project.yml`, Swift 5 language mode, iOS 17) around the `ServarrKit` package, which holds everything testable: lenient `Decodable` models (unknown keys ignored, wrong-typed or missing values fall back, like the Android models), `APIClient` (paths are relative to the server URL so sub-path installs work; a 401 on a signed-in client calls `onUnauthorized`, which signs out), and `@MainActor @Observable` screen models mirroring the Android view models. `LoginModel` keeps the Plex rules from the Android fix: a poll with no answer (`APIError.noResponse`) never ends the wait, `onResume()` cancels the nap so it polls at once, and the Plex page is an in-app `SFSafariViewController` sheet so the app stays in front. Run `cd ios/ServarrKit && swift test`; fakes in tests must be thread-safe, since `ServerModel` fetches two things concurrently. The app stores the token in the Keychain (`AfterFirstUnlockThisDeviceOnly`, so the notification's Retry works while locked) and clears a leftover one on first launch after a reinstall. Info.plist sets only `NSAllowsArbitraryLoads`, because adding `NSAllowsLocalNetworking` makes iOS ignore it. The `testflight` job archives on `macos-26` (uploads need the iOS 26 SDK) with automatic signing through the App Store Connect API key, version from the tag and build number `YYYYMMDD.HHMM`, and is skipped with a notice when the secrets are missing
- **Invites** — the web page and `/api/v1/invites` share `_plex_libraries()`, `_invites_with_grants()` (status flags plus a `state` string) and `_revoke_grant()` (removes the Plex friend, then marks the grant revoked even if Plex failed, returning a fixed reason). API responses never carry exception text (CodeQL `py/stack-trace-exposure`): log it and return a fixed phrase, as `v1_invites`' `plex_error` does. Build invite links only with `invite_url()` (also a Jinja global): it prefers `PUBLIC_URL` (setting kind `base_url`, validated as an http(s) address with no query or fragment) and falls back to `request.host_url`, which from the app is often a LAN address
- **Path prefix matching** — `path_has_prefix()` is the only correct way to test a path against a `SECTION_MAPPING` / `PATH_REPLACEMENTS` key; a bare `str.startswith` matches mid-segment (`/mnt/media/tv` vs `/mnt/media/tv4k`). Use `safe_int()` for anything user-supplied that must be an integer — `load_config()` runs at import, so a raising conversion there prevents startup entirely
- **Deduplication** — duplicate webhooks for the same folder are merged while a task is in-flight
- **Quality/custom format caching** — fetched from Sonarr/Radarr API, refreshed every 6 hours
- **PJAX navigation** — nav-link clicks swap only `#page-content` and `#page-style` in-place; `manual_ui.html` is the persistent outer shell and all other page templates supply only their inner content block. Cleanup callbacks registered as `window.__pjaxCleanup` are called before each swap.
- **Tab pages are whole documents** — every tab template (`manual_ui.html`, `stats.html`, `invites.html`, `settings.html`) carries its own head CSS, header and nav, and PJAX swaps in the new page's `#page-content` and `#page-style`. A new tab therefore needs its nav link added to every template, and its `#page-style` must hold all the CSS the page needs, header included. `.header-nav` wraps, so the nav fits on a phone. `/api/stats` and the Stats tab share `_stats_payload()`; the tab polls `/api/stats` every 5 s while visible and clears its timer in `window.__pjaxCleanup`
- **Sync-tab-only chrome** — the tag legend (`.legend`) and back-to-top button (`#back-to-top`) are only relevant on the Sync tab; the PJAX handler hides them on navigation away and re-injects them from the fetched HTML when returning to `/` if they were never in the DOM.

### Flask Routes

| Route | Method | Auth | Purpose |
|---|---|---|---|
| `/webhook/sonarr` | POST | none (CSRF exempt) | Sonarr webhook receiver |
| `/webhook/radarr` | POST | none (CSRF exempt) | Radarr webhook receiver |
| `/` | GET/POST | session | Sync tab — manual scan UI + history |
| `/stats` | GET | session | Stats tab: sync totals and queue (demo mode counts `_demo_history()`) |
| `/invites` | GET | session | Invite management tab |
| `/invites/create` | POST | session | Create a new invite link |
| `/invites/revoke/<token>` | POST | session | Revoke an invite link |
| `/invites/revoke_grant/<id>` | POST | session | Revoke an accepted grant |
| `/invite/<token>` | GET | none | Public invite landing page |
| `/invite/<token>/accept` | POST | none | Accept an invite (adds Plex friend) |
| `/onboarding` | GET/POST | none | First-run setup wizard (admin password + connect Plex), shown instead of login.html until PLEX_TOKEN is configured |
| `/login` | GET/POST | — | Login page |
| `/auth/plex/start` | POST | none (CSRF exempt) | Create a Plex.tv PIN, return the auth URL for "Sign in with Plex" |
| `/auth/plex/poll` | GET | none | Poll a Plex.tv PIN; logs the session in once claimed |
| `/logout` | GET | session | Logout |
| `/settings` | GET/POST | session | Settings page — view/edit DB-backed config not pinned by env vars |
| `/api/plex/discover` | POST | session (CSRF exempt) | List Plex servers tied to the account behind a token |
| `/api/plex/token/poll` | GET | session | Poll a Plex.tv PIN and return the raw token (Settings page "grab token" button) |
| `/health` | GET | none | Health check (Plex, rclone, queue depth) |
| `/api/stats` | GET | none | Aggregate stats (Homepage widget) |
| `/api/sessions` | GET | session | Raw Plex session data for Now Playing |
| `/api/scan/library` | POST | session (CSRF exempt) | Trigger a full Plex library section scan |
| `/api/libraries` | GET | session | List Plex library sections |
| `/api/geoip` | GET | session | Server-side IP geolocation proxy (cached) |
| `/api/maptile/<z>/<x>/<y>.png` | GET | session | Proxy + 24 h disk cache for OpenStreetMap tiles |
| `/api/server-stats` | GET | session | Plex server CPU / RAM / bandwidth stats |
| `/api/plex-update` | GET | session | Whether a Plex Media Server update is available (cached 1 h) |
| `/api/thumb` | GET | session | Proxy Plex artwork thumbnails |
| `/api/history/<id>/retry` | POST | session + CSRF | Re-queue a failed sync (Sync tab ↻ Retry) |
| `/settings/apps/<id>/revoke` | POST | session + CSRF | Sign an Android app device out (Settings → Connected apps) |
| `/api/v1/info` | GET | none | App name and `api_version`, so the app can confirm the address |
| `/api/v1/auth/login` | POST | none (throttled) | Username + password → device token |
| `/api/v1/auth/plex/start` | POST | none | Start app Plex sign-in; returns PIN id, auth URL and `poll_secret` |
| `/api/v1/auth/plex/poll` | POST | `poll_secret` | Poll that PIN; issues a device token for the owner's account |
| `/api/v1/auth/logout` | POST | token | Revoke this device's token |
| `/api/v1/push/register` | POST | token | Store this device's APNs token (`{"token", "environment"}`); returns whether the server can push |
| `/api/v1/push/unregister` | POST | token | Stop pushes to this device |
| `/api/v1/push/test` | POST | token | Send this device a test push; 409 if push or the device isn't set up, 502 with a fixed reason if Apple refused |
| `/api/v1/history` | GET | token | History JSON (`page`, `per_page`, `q`, `status`, `quality`, `profile`, `after_id`) |
| `/api/v1/history/<id>/retry` | POST | token | Retry a failed sync |
| `/api/v1/scan` | POST | token | Queue a path scan (`{"path": ...}`) |
| `/api/v1/libraries` | GET | token | List Plex library sections |
| `/api/v1/libraries/<id>/scan` | POST | token | Full scan of one section |
| `/api/v1/sessions`, `/server-stats`, `/stats`, `/thumb` | GET | token | Same data as the web endpoints of the same name |
| `/api/v1/invites` | GET | token | Invites with grants, `state` (`active` / `revoked` / `expired` / `full`), `url`, and `public_url` |
| `/api/v1/invites` | POST | token | Create an invite from the web form's fields as JSON (same defaults); 201 with the invite |
| `/api/v1/invites/<token>/revoke` | POST | token | Revoke an invite link |
| `/api/v1/invites/grants/<id>/revoke` | POST | token | Remove a joined user from Plex and mark the grant revoked; `warning` if Plex refused |

## Skipped Webhook Events

Delete events are intentionally skipped — upgrades are handled by the subsequent `Download` event:

```python
_SKIP = {'Grab', 'EpisodeFileDelete', 'EpisodeFileDeleted', 'SeriesDelete',
         'MovieFileDelete', 'MovieFileDeleted', 'MovieDelete'}
```

## Dependencies

```bash
pip install -r requirements.txt
# flask, flask-wtf, python-dotenv, requests, PlexAPI
```

## Git Workflow

**Base branch: `dev`** — all changes must be branched off `dev` and PRs target `dev`. Never branch off or PR directly to `master`.

Before making any changes, always:

1. Check if the current working branch (if one exists from a previous session) has any open PRs
   - If it has open PRs, continue making changes on that branch (do not delete it)
   - If it has no open PRs, delete it and create a fresh branch based off `dev`
2. Create a fresh branch based off `dev` (only if the old branch was deleted)
3. Then make your changes on the new branch

```bash
git checkout dev
git pull origin dev

# Check for open PRs before deleting the old branch
gh pr list --head <old-branch> --state open
# If no open PRs:
git branch -D <old-branch>   # delete old branch
git checkout -b claude/<feature-name>
# If open PRs exist:
git checkout <old-branch>    # continue working on the existing branch
```

This ensures changes are always based on the latest `dev` and avoids stale branch state, while preserving branches that have open PRs under review.

### Branch Naming

```
claude/<feature-name>   AI-authored feature/refactor branches
fix/<description>       Bug fixes
hotfix/<description>    Critical production fixes (branch from master)
```

### Commit Messages

Use [Conventional Commits](https://www.conventionalcommits.org/):

```
<type>(<scope>): <subject>
```

| Type | Use for |
|---|---|
| `feat` | New feature |
| `fix` | Bug fix |
| `refactor` | Code change that isn't a fix or feature |
| `chore` | Maintenance, deps, release housekeeping |
| `docs` | Documentation only |

Examples:
```
feat(invites): add time-limited access expiry
fix(webhook): handle missing episodeFile on rename events
refactor: extract _sleep_interruptible helper
chore: release v0.24.0
```

- Subject line: imperative mood, no period, ≤72 chars
- Body (optional): explain *why*, not *what*
- Footer: `Closes #123` or breaking change note

### Pull Requests

- Title matches commit message format: `type(scope): description`
- Target branch: always `dev`
- Body: bullet summary of what changed + manual test checklist

## Tests

The server has no automated test suite. Validate changes manually via the `/health` endpoint and the web UI, or by firing test webhooks from Sonarr/Radarr.

The Android app has JVM tests: `cd android && ./gradlew testDebugUnitTest lintDebug`. CI runs them, plus the debug and release builds, on every change under `android/`.

The iPhone app's logic is tested in its package: `cd ios/ServarrKit && swift test` (works with the Linux Swift toolchain too). CI runs it on macOS and builds the app for the simulator on every change under `ios/`.

## Docker

```bash
docker build -t media-servarr-sync .
docker compose up -d
```

- Non-root user `appuser` (uid 1000)
- Data volume: `media-servarr-sync-data:/data`
- Healthcheck: `GET /health` every 30s
