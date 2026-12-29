<p align="center">
  <img src="logo.svg" width="96" height="96" alt="Media Servarr Sync logo">
</p>

# Media Servarr Sync

<p align="center">
  <a href="https://github.com/JohnFawkes/Media-Servarr-Sync/stargazers"><img src="https://img.shields.io/github/stars/JohnFawkes/Media-Servarr-Sync?style=flat-square&color=yellow" alt="GitHub Stars"></a>
  <a href="https://github.com/JohnFawkes/Media-Servarr-Sync/releases/latest"><img src="https://img.shields.io/github/v/release/JohnFawkes/Media-Servarr-Sync?style=flat-square&color=blue" alt="Latest Release"></a>
  <a href="https://github.com/JohnFawkes/Media-Servarr-Sync/pkgs/container/media-servarr-sync"><img src="https://img.shields.io/badge/docker-ghcr.io-blue?style=flat-square&logo=docker" alt="Docker"></a>
  <a href="https://github.com/JohnFawkes/Media-Servarr-Sync/blob/master/LICENSE"><img src="https://img.shields.io/github/license/JohnFawkes/Media-Servarr-Sync?style=flat-square&color=green" alt="License"></a>
</p>

> ⚠️ **AI-Generated Project** — This project was built with the assistance of [Claude AI](https://claude.ai) by Anthropic. Review all code before running it in your environment.

A lightweight webhook receiver that listens for **Sonarr** and **Radarr** events and triggers a targeted **partial Plex library scan** — no full library refreshes needed. Optionally integrates with **rclone VFS** to clear the cache before scanning (enable only if you use an rclone mount).

```
Sonarr / Radarr  →  media-servarr-sync  →  [rclone vfs/forget + vfs/refresh]  →  Plex partial scan
                                                  (optional, USE_RCLONE=true)
```

---

## Features

- **Targeted scans** — only the affected show/movie folder is scanned, not the whole library
- **rclone optional** — works standalone without rclone; enable with `USE_RCLONE=true` if you use a VFS mount
- **Deduplication** — duplicate webhooks for the same folder are dropped while a sync is already in-flight
- **Configurable delay** — wait N seconds after the webhook before scanning (gives Sonarr/Radarr time to finish writing)
- **Minimum file age** — optionally hold off scanning until a file is at least N seconds old
- **Retry on timeout** — Plex scan attempts retry up to 3 times with automatic reconnection on stale sessions
- **Notifications** — send a summary of every sync (or just the failures) to one or more targets, optionally tagging a user, role or the whole channel: Discord, Telegram, Slack, ntfy, Gotify, email, Matrix and 100+ more via [Apprise](https://github.com/caronc/apprise/wiki), or any webhook that accepts JSON. A **Save & Send Test** button on the Settings page confirms they work
- **Health endpoint** — `/health` exposes queue depth, Plex connectivity, rclone mode, and recent sync history
- **Stats API** — `/api/stats` returns aggregate sync counts, queue state, and last sync info — ready for [Homepage](https://gethomepage.dev) `customapi` widget
- **Manual trigger UI** — password-protected web UI at `/` for ad-hoc scans
- **Sign in with Plex** — log in via Plex.tv's PIN-based OAuth instead of a password; bootstraps `PLEX_TOKEN` automatically on first sign-in
- **Settings page** — view and edit every configurable value from the web UI at `/settings`. Values already set via environment variables are shown locked (env always wins); everything else is editable and saved to `/data/settings.db`, taking effect immediately with no restart. Includes one-click Plex server discovery for the signed-in account
- **Sync history** — paginated sync results (path, status, duration, errors) with server-side path search and status filter (All / OK / Failed)
- **Retry failed syncs** — every failed entry, a single episode or a whole batch, has a **↻ Retry** button that scans the same folder again with the same episode, quality and profile details. A retry starts straight away, skipping `WEBHOOK_DELAY` and `SYNC_COOLDOWN`, and is marked `retry` in the history. The failed entry then shows how it went: `↻ retrying…` while it runs, then `✓ fixed by retry` (with a hollow green dot) or `✗ retry failed`, in which case the newer entry has its own Retry button. A failure fixed by a later retry in the chain shows as fixed too. With rclone enabled, failures recorded before this version can't be retried this way, because the original Sonarr/Radarr path wasn't saved; queue those from *Trigger path scan*
- **Auto retry** — with `AUTO_RETRY=true` (or *Settings → Auto Retry*), a failed sync is scanned again on its own `AUTO_RETRY_DELAY` after it failed (`15m` by default), up to `AUTO_RETRY_ATTEMPTS` times (`3`), each waiting the same delay. The failed entry shows when, e.g. `↻ auto-retry at 14:05 (1/3)`, and **↻ Retry** still works straight away; manual retries don't use up the automatic attempts. Automatic retries are marked `auto-retry` in the history. A failure isn't retried once a later sync of the same folder succeeds, nor more than a day after its retry was due, so switching this on doesn't rescan old failures. Each failed attempt is a new failure, so with `NOTIFY_ON=error` you're notified for each one
- **Episode display** — for Sonarr events, the episode filename (e.g. `Show.S01E01.mkv`) is shown beneath the season folder path; batch imports show an episode-count badge that reveals all individual filenames on hover (filenames wrap fully, no truncation)
- **Quality & profile tags** — each history entry displays colour-coded tags for the file quality (blue), quality profile (green, resolved via the Sonarr/Radarr API), and any custom formats (purple); hover a tag to see its label
- **Filterable tags** — click any quality or profile tag to filter the history list to matching entries; active filters appear as dismissible pills in the filter bar and are preserved across search and pagination
- **Tag colour legend** — a horizontal fixed panel to the left of the Sync UI explains what each tag colour means; visible on wide viewports where there's room beside the main column, hidden on narrow screens
- **Configurable auto-refresh** — set the refresh interval for Now Playing and Sync history independently via a number input on each card; `0` = live (1-second polling), `-1` = off, any positive integer = interval in seconds with a live countdown. Preference persists in `localStorage` across page loads and tab switches
- **Now Playing** — active Plex streams shown directly on the Sync tab: player info, artwork, progress bar, stream quality (including **HW Transcode** detection), and an interactive map of the player's approximate location. On wide viewports the card pins as a fixed left sidebar below the tag legend
- **Server stats** — live CPU % and RAM % sparkline charts (System vs Plex process) and current LAN/WAN bandwidth, shown directly on the Sync tab. Powered by the Plex `/statistics/resources` and `/statistics/bandwidth` APIs; polled every 30 s with no external CDN. On wide viewports the card pins as a fixed right sidebar
- **Stats tab** — sync totals for the history window (OK, failed, and per source: Sonarr, Radarr, manual), the average sync time, and the queue (queued, in flight, deferred), updated every 5 seconds; it also warns when the sync worker has stopped
- **Full library scan** — trigger a full Plex section scan directly from the Sync tab via a library selector dropdown
- **Invite management** — create time-limited invite links for new Plex users; configure allowed libraries, permissions, max uses, and expiry; track and revoke accepted invites. Set `PUBLIC_URL` so the links work for people outside your network. Also in the Android and iPhone apps
- **Single-page navigation** — tab switching uses PJAX (in-place content swap) with no full page reload
- **Self-hosted fonts** — IBM Plex Mono and IBM Plex Sans are served from the container; no external CDN requests, works behind strict reverse proxies
- **Android app** — a native companion app for sync history with Retry, failure notifications, Now Playing, server stats and scans, signed in per device. See [Android app](#android-app)
- **iPhone app** — the same app for iOS 17 and newer, through TestFlight, with failed syncs sent as push notifications the moment they happen. See [iPhone app](#iphone-app)

---

## **📷Screenshots**

* **Login**
![Login](screenshots/login.png)

* **Dashboard (Sync History)**
![Episode Count Hover & WebUI Dashboard](screenshots/episode_count.png)

* **Dashboard (Wide — with sidebars)**
![Dashboard wide desktop with sidebars](screenshots/dashboard_wide.png)

* **Invite Management**
![Invites](screenshots/invites.png)

## Quick Start

### 1. Clone

```bash
git clone https://github.com/johnfawkes/media-servarr-sync.git
cd media-servarr-sync
```

### 2. Configure

```bash
cp .env.example .env
# Edit .env with your values
```

### 3. Run

```bash
docker compose up -d
```

---

## Configuration

All configuration is done via environment variables (or a `.env` file in the project root).

### Core settings

| Variable | Required | Default | Description |
|---|---|---|---|
| `PLEX_URL` | ✔️ | `http://127.0.0.1:32400` | URL of your Plex Media Server |
| `PLEX_TOKEN` | ✔️ | — | Your Plex authentication token ([how to find it](https://support.plex.tv/articles/204059436)) |
| `PLEX_TIMEOUT` | | `60` | Plex API call timeout. Accepts same duration format as `WEBHOOK_DELAY` e.g. `60`, `2m` |
| `PLEXAPI_HEADER_IDENTIFIER` | | `media-servarr-sync` | Stable client identifier sent to Plex — prevents a new device being registered on every container restart |
| `TZ` | | `UTC` | IANA timezone for log timestamps and sync history, e.g. `America/New_York`, `Europe/London` |
| `PORT` | | `5000` | Port the webhook receiver listens on |
| `WEBHOOK_DELAY` | | `30` | Time to wait after receiving a webhook before acting. Accepts `30`, `30s`, `5m`, `1h` |
| `MINIMUM_AGE` | | `0` | Minimum file age before scanning. Same format as `WEBHOOK_DELAY`. `0` disables |
| `SYNC_COOLDOWN` | | `5m` | After a path finishes processing, ignore further webhooks for it during this window. Prevents duplicate history entries when Sonarr fires a trailing `Rename` event after a `Download`. Set to `0` to disable. |
| `HISTORY_DAYS` | | `7` | Number of days to retain sync history. Older entries are auto-deleted. |
| `AUTO_RETRY` | | `false` | Retry failed syncs automatically. See *Auto retry* under Features |
| `AUTO_RETRY_DELAY` | | `15m` | How long after a failure to retry it. Same format as `WEBHOOK_DELAY`, at least `1m` |
| `AUTO_RETRY_ATTEMPTS` | | `3` | Automatic retries per failure (1–10) before it's left for a manual **↻ Retry** |
| `SECTION_MAPPING` | ✔️ | `{}` | JSON map of path prefixes → Plex library section IDs |
| `PATH_REPLACEMENTS` | | `{}` | JSON map: Sonarr/Radarr path prefix → path as seen inside this container |
| `SONARR_URL` | no | — | Sonarr base URL, e.g. `http://sonarr:8989`. Enables quality profile and custom format lookups for Sonarr sync history entries |
| `SONARR_API_KEY` | no | — | Sonarr API key (Settings → General → Security). Required alongside `SONARR_URL` |
| `RADARR_URL` | no | — | Radarr base URL, e.g. `http://radarr:7878`. Enables quality profile and custom format lookups for Radarr sync history entries |
| `RADARR_API_KEY` | no | — | Radarr API key (Settings → General → Security). Required alongside `RADARR_URL` |
| `MANUAL_USER` | | `admin` | Username for the manual trigger UI |
| `MANUAL_PASS` | | `password` | Password for the manual trigger UI. Usually best left unset and chosen during first-run setup, where it's stored hashed. See [Admin password](#admin-password) |
| `SECRET_KEY` | ✔️  | `random` | Secret used to sign session cookies. Generate with `python3 -c "import secrets; print(secrets.token_hex(32))"` |
| `SESSION_COOKIE_SECURE` | | `auto` | When the login cookie is marked `Secure` (HTTPS-only): `auto`, `always`, or `off`. See [Login cookie over HTTPS](#login-cookie-over-https) |
| `NOTIFY_URLS` | | — | One or more notification targets (comma- or newline-separated). Any [Apprise](https://github.com/caronc/apprise/wiki) URL, or a plain webhook. See [Notifications](#notifications) |
| `NOTIFY_ON` | | `error` | Which results to send: `error` (failures only), `all` (every sync), or `off` |
| `NOTIFY_MENTION` | | — | Who to tag in the notification, e.g. `@everyone` or `user:123456789`. See [Tagging someone](#tagging-someone) |
| `NOTIFY_MENTION_ON` | | `error` | When to attach the tag: `error` (failures only) or `all` |
| `NOTIFIARR_DELIVERY` | | `apprise` | How `notifiarr://` targets are sent: `apprise` or `direct`. See [Notifiarr](#notifiarr) |
| `NOTIFIARR_MENTION_EMOJI` | | — | What goes in front of the tag with `direct` delivery, e.g. `🔔`. Blank for nothing |
| `PUBLIC_URL` | | — | The address people outside your network use to reach this server, e.g. `https://sync.example.com`. Invite links use it, so a link copied from the app, or from the dashboard opened on a LAN address, still works for the person you send it to. Unset, links use the address the page or app is connected to |
| `APNS_KEY_ID` | | — | Key ID of the Apple push (APNs) key, for iPhone failure alerts. See [Failure alerts on iPhone](#failure-alerts-on-iphone) |
| `APNS_TEAM_ID` | | — | Apple Developer Team ID that owns the key |
| `APNS_AUTH_KEY` | | — | The key itself: the `.p8` file's text, or a path to it in `/data` or `/run/secrets`, such as `/data/AuthKey_ABC123DEFG.p8` |
| `APNS_TOPIC` | | `io.github.johnfawkes.mediaservarrsync` | Bundle ID of the iPhone app. Change it only for a build under your own bundle ID |
| `MEDIA_ROOT` | | `/mnt/media` | Host path to your media root, mounted into the container (only needed if `MINIMUM_AGE > 0`) |
| `CONTAINER_MEDIA` | | `/mnt/media` | Path **inside this container** where `MEDIA_ROOT` is mounted — must match the path Plex uses to see your files |

### Login cookie over HTTPS

The login session lives in a cookie. Marking it `Secure` stops the browser ever
sending it over plain HTTP, where anyone on the network path could read it.
`SESSION_COOKIE_SECURE` controls that:

| Value | Cookie is `Secure` | Use when |
|---|---|---|
| `auto` (default) | only when the page was served over HTTPS | almost always — HTTPS through a domain *and* plain `http://` on the LAN both keep working |
| `always` | on every response | you only ever reach the UI over HTTPS |
| `off` | never | the old behaviour |

`auto` recognises HTTPS behind a reverse proxy from the `X-Forwarded-Proto`
header that nginx, Caddy, Traefik and Nginx Proxy Manager set. If your proxy
terminates TLS but doesn't send it, `auto` behaves like `off` — set `always`
instead.

The Settings page won't let you pick `always` while you're connected over plain
HTTP, because a browser discards a `Secure` cookie on an `http://` page and you'd
be logged out with no way back in. If you set it in `.env` and get locked out
over HTTP, set `SESSION_COOKIE_SECURE=auto` and restart. `true` and `false` are
accepted as aliases for `always` and `off`.

### Rclone settings

Set `USE_RCLONE=true` **only** if you serve your media through an rclone VFS mount. If you use a direct disk, NFS, MergerFS, or any non-rclone mount, leave this `false` and ignore all other `RCLONE_*` variables.

| Variable | Required | Default | Description |
|---|---|---|---|
| `USE_RCLONE` | | `false` | Enable rclone VFS cache clearing before each scan |
| `RCLONE_RC_URL` | if rclone | — | rclone RC endpoint, e.g. `http://rclone:5572` |
| `RCLONE_RC_USER` | | — | rclone RC username (if auth is enabled) |
| `RCLONE_RC_PASS` | | — | rclone RC password (if auth is enabled) |
| `RCLONE_MOUNT_ROOT` | | — | Absolute path of the rclone mount root, e.g. `/mnt/media` |
| `RCLONE_PATH_REPLACEMENTS` | | `{}` | JSON map: Sonarr/Radarr path prefix → rclone host path |

### Notifications

A failed scan is otherwise invisible until you happen to open the dashboard. Set
`NOTIFY_URLS` to one or more targets and every sync result matching `NOTIFY_ON`
is sent to all of them.

Targets are separated by commas or newlines, so you can fan out to several
places at once:

```env
NOTIFY_URLS=discord://webhook_id/webhook_token,ntfy://ntfy.sh/my-topic
```

Delivery goes through [Apprise](https://github.com/caronc/apprise/wiki), so
anything on its [supported-services list](https://github.com/caronc/apprise/wiki#notification-services)
works — 100+ of them. A few common ones:

| Service | Example target |
|---|---|
| Discord | `discord://webhook_id/webhook_token` (or paste the raw webhook URL) |
| Slack | `slack://TokenA/TokenB/TokenC/#channel` (or the raw `hooks.slack.com` URL) |
| ntfy | `ntfy://ntfy.sh/my-topic`, or `https://ntfy.sh/my-topic` |
| Gotify | `gotify://gotify.example.com/token` |
| Telegram | `tgram://bot_token/chat_id` |
| Pushover | `pover://user_key@app_token` |
| Email | `mailto://user:pass@gmail.com` |
| Matrix | `matrix://user:pass@matrix.org/#room` |
| Generic JSON | `json://host/path` — Apprise's own payload format |

Failures are sent with a raised priority (and shown red in Discord); successes
are sent as normal-priority / green.

`NOTIFY_ON` accepts:

| Value | Sends |
|---|---|
| `error` (default) | Only syncs that failed |
| `all` | Every completed sync |
| `off` | Nothing |

#### Tagging someone

`NOTIFY_MENTION` adds a mention so a failure actually gets somebody's
attention, instead of sitting unread in a channel:

```env
NOTIFY_MENTION=@everyone
NOTIFY_MENTION=user:123456789012345678
NOTIFY_MENTION=role:987654321098765432 @here
```

Separate several with spaces or commas. The shorthand is portable — each
target gets it in its own service's syntax, so one setting works even when you
notify Discord and Slack at once:

| You write | Discord gets | Slack gets | Elsewhere |
|---|---|---|---|
| `@everyone` | `@everyone` | `<!everyone>` | `@everyone` |
| `@here` | `@here` | `<!here>` | `@here` |
| `user:<id>` | `<@id>` | `<@id>` | *omitted* |
| `role:<id>` | `<@&id>` | `<!subteam^id>` | *omitted* |
| `@someone` | `@someone` | `@someone` | `@someone` |

**Notifiarr** (`notifiarr://apikey/#channel`) gets the Discord column, because
Notifiarr posts to Discord through its own bot and pings whoever it finds
written in Discord syntax. Its API pings at most one user and one role per
message: the first `user:` and the first `role:` you list. It has no ping for
`@everyone` or `@here`; those appear in the message as text only, so tag a role
instead.

##### Notifiarr

`NOTIFIARR_DELIVERY` picks how `notifiarr://` targets are sent. Both use the
same URL and API key, and both ping the same way:

| | `apprise` (default) | `direct` |
|---|---|---|
| Sent by | Apprise's Notifiarr plugin | the app, straight to Notifiarr's API |
| Line above the message | `👉` + the tag, fixed by Apprise | `NOTIFIARR_MENTION_EMOJI` + the tag |
| Tag inside the message | repeated | shown once, above it |
| Message header | `Apprise` | `Media Servarr Sync`, or `?source=` |

`NOTIFIARR_MENTION_EMOJI` can be any emoji or short text, such as `🔔` or
`[ALERT]`; leave it blank for just the tag. It only appears when the message
carries a tag. Apprise has no option to change its `👉`, so the emoji only
works with `direct`. Notifiarr targets are always sent directly when Apprise
isn't installed.

Anything already written in a service's own markup (`<@123>`, `<!here>`,
`<!subteam^S1>`) is passed through to Discord and Slack untouched. Raw ids are
dropped for services that have no mention syntax — a bare `<@123>` in an ntfy
push is just clutter — so only the readable forms appear there.

On Discord the tag is placed where it actually triggers a notification: a
mention that appears only inside an embed is rendered but pings nobody, so it
is also sent as the message's top-level content.

`NOTIFY_MENTION_ON` decides when the tag is attached — `error` (the default)
tags only failures, `all` tags every notification. A **Save & Send Test**
always includes it, so you can check the tag works. For Discord you can also
use Apprise's own `?ping=` parameter on the URL if you prefer.

Notifications are dispatched on a background thread, so a slow or unreachable
target never delays a scan. Each target is delivered independently — one dead
webhook doesn't stop the others — and any failures are logged with the target
redacted to its scheme and host, so tokens never reach the log.

The Settings page has a **Save & Send Test** button that saves your settings and
then fires a test notification to every configured target, so you can confirm
they work end to end. Targets are validated on save: an unusable URL is reported
rather than silently swallowed.

#### Plain webhooks

Any `http(s)://` URL that Apprise doesn't recognise as a specific service gets
the full sync result as a JSON POST — useful for wiring into your own script:

```json
{
  "event": "sync",
  "title": "Sync failed — SONARR",
  "message": "Path: /mnt/media/tv/Show/\nEpisode: Show.S01E01.mkv\n...",
  "status": "error",
  "label": "SONARR",
  "path": "/mnt/media/tv/Show/",
  "episode": "Show.S01E01.mkv",
  "quality": "WEB-DL-1080p",
  "quality_profile": "WEB-1080p",
  "custom_formats": ["ATMOS", "HDR"],
  "duration_s": 60.0,
  "error": "ReadTimeout: Plex did not respond within 60s",
  "ts": "2026-01-01T00:00:00-05:00"
}
```

Bare Gotify `/message?token=…` URLs are also handled directly. Apprise is an
optional dependency: if it isn't installed, plain webhooks plus raw
Discord/Slack/Gotify/ntfy URLs still work, and other schemes are reported as
unsupported.

### Admin password

The web UI password can come from one of two places:

- **First-run setup or the Settings page** — stored in `/data/settings.db` as a
  salted scrypt hash, never as the password itself. The Settings field is always
  shown empty: leave it empty to keep the current password, or type a new one to
  replace it. A password saved by an earlier version, which kept it in plain
  text, is converted to a hash automatically the first time this version starts.
- **`MANUAL_PASS` in `.env`** — used exactly as written and never rewritten,
  since it's your file. It overrides anything saved in the UI and locks the
  Settings field. To keep the password itself out of `.env` as well, set
  `MANUAL_PASS` to a hash instead:

  ```bash
  docker compose exec media-servarr-sync python -c "import getpass; from werkzeug.security import generate_password_hash as h; print(h(getpass.getpass()))"
  ```

  The hash contains `$` characters, which Docker Compose would otherwise read
  as variables, so wrap it in **single quotes** in `.env`:
  `MANUAL_PASS='scrypt:32768:8:1$…$…'`. If you set it under `environment:` in
  `compose.yaml` instead, write every `$` as `$$`.

**Rolling back:** a version older than this one can't read the hash, so after
downgrading, the saved password is refused. Set `MANUAL_PASS` in `.env` and
restart to get back in.

### Duration format

`WEBHOOK_DELAY`, `MINIMUM_AGE`, and `SYNC_COOLDOWN` accept:

| Format | Meaning |
|---|---|
| `30` or `30s` | 30 seconds |
| `5m` | 5 minutes |
| `1h` | 1 hour |
| `1d` | 1 day |

### Path mappings

These are JSON objects mapping path **prefixes**. Matching is case-insensitive and longest-prefix wins.

**`PATH_REPLACEMENTS`** — translates paths from how Sonarr/Radarr report them to the path Plex uses (i.e. your `CONTAINER_MEDIA` prefix):

```env
PATH_REPLACEMENTS={ "/data/tv": "/mnt/media/tv", "/data/movies": "/mnt/media/movies" }
```

**`RCLONE_PATH_REPLACEMENTS`** — only needed when `USE_RCLONE=true`. Translates paths to the form needed for the rclone RC call:

```env
RCLONE_PATH_REPLACEMENTS={ "/data/tv": "/mnt/media/tv" }
```

**`SECTION_MAPPING`** — maps a path prefix to a Plex library section ID. To find your section IDs, visit:

```
http://YOUR_PLEX_IP:32400/library/sections?X-Plex-Token=YOUR_TOKEN
```

```env
SECTION_MAPPING={ "/mnt/media/tv": "1", "/mnt/media/movies": "2" }
```

---

## Webhook Setup

### Sonarr

1. Go to **Settings → Connect → + (Add Connection) → Webhook**
2. Set the URL to: `http://media-servarr-sync:5000/webhook/sonarr`
3. Enable events: **On Import**, **On Upgrade**

### Radarr

1. Go to **Settings → Connect → + (Add Connection) → Webhook**
2. Set the URL to: `http://media-servarr-sync:5000/webhook/radarr`
3. Enable events: **On Import**, **On Upgrade**

---

## Android app

**Servarr Sync** is a native Android companion app (Android 8.0 or newer). It shows the same server the web UI does:

- **History** — every sync with its episodes and quality tags, searchable, filterable to failures, with **↻ Retry** on failed entries
- **Failure alerts** — optional notifications when a sync fails, each with a **Retry** button. The app checks about every 15 minutes (Android's shortest interval for background work), and battery saving can delay a check
- **Now Playing** — active Plex streams with artwork, progress and transcode details
- **Server** — Plex CPU and RAM, bandwidth and sync totals, updated every 5 seconds or straight away when you pull down
- **Scan** — queue a scan of one folder, using the path as Sonarr or Radarr sees it, or a full scan of a library
- **Invites** — create an invite link with the same choices as the dashboard (libraries, downloads, Live TV, Plex Home, how long access lasts, when the link expires, how many people can use it), then share or copy it. Revoke a link, or remove someone who joined. If the links would only work on your own network, the tab says so: set `PUBLIC_URL`
- **App updates** — check for a newer version from Settings, then download and install it without leaving the app (see *Updates* below)

### Install

Download `media-servarr-sync-vX.Y.Z.apk` from the [latest release](https://github.com/JohnFawkes/Media-Servarr-Sync/releases/latest) on your phone and open it. Android asks you to allow installs from your browser or file manager the first time. Each release's APK has a matching `.sha256` file. Later releases install over the top and keep you signed in.

### Test builds

Every change to the app on `dev` also publishes a test build as the **android-dev** pre-release. This link always downloads the newest one, so you can install it straight from your phone's browser:

https://github.com/JohnFawkes/Media-Servarr-Sync/releases/download/android-dev/media-servarr-sync-dev.apk

It installs as **Servarr Sync Dev**, a separate app from the released one, so you can keep both. Once the release signing secrets below are set, each test build installs over the previous one. Until then each is signed with a temporary key, so uninstall the old one first.

### Updates

**Settings → App updates → Check for updates** asks GitHub whether there's something newer. If there is, **Download and install** downloads it (progress shows in the app and in the notification shade) and then opens Android's installer. The first time, Android asks you to let Servarr Sync install apps; allow it, come back and tap **Install**. If the download fails, **Download in browser** fetches the same APK.

- The released app checks for the newest release that has an APK attached, and **Servarr Sync Dev** for the newest android-dev test build. Debug builds don't check.
- An update only installs over the app you have when both are signed with the same key. A build signed with a temporary key (see *Test builds*) has to be uninstalled first.
- The check goes straight from the phone to GitHub's public API, which allows 60 checks an hour from one network address. Nothing about your server is sent.

### Sign in

Enter the address you open the dashboard at, as the phone reaches it: a LAN address like `http://192.168.1.10:5000`, or your reverse-proxy or VPN hostname. Then sign in with the admin username and password, or **Sign in with Plex**. Plex sign-in accepts only the Plex account the server is connected to, and only once the server has a `PLEX_TOKEN`. It opens Plex's page in a browser tab; after signing in there, come back to the app (the Plex page doesn't close by itself) and it finishes signing you in.

- Plain `http://` works. So does HTTPS with a certificate from your own CA, once that CA is installed on the phone (search Android's Settings for *CA certificate*)
- After 10 failed sign-ins in 10 minutes from one address, sign-in from that address is refused for up to 10 minutes. Behind a reverse proxy every phone shares the proxy's address

### Signed-in devices

Each sign-in gets its own token, and the server keeps only a hash of it. Devices stay signed in until they sign out: from the app's **Settings** tab, or from the dashboard's **Settings → Connected apps**, which lists each device with when it was last used and from where. **Changing the admin password doesn't sign devices out**; sign them out under Connected apps.

### Release signing (maintainers)

The release workflow builds the APK from the release tag and signs it with a key kept in repository secrets. Create the key once:

```bash
keytool -genkeypair -keystore media-servarr-sync.jks -storetype PKCS12 \
  -alias media-servarr-sync -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 media-servarr-sync.jks > media-servarr-sync.jks.b64
```

Then add these under *Settings → Secrets and variables → Actions*:

| Secret | Value |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | Contents of `media-servarr-sync.jks.b64` |
| `ANDROID_KEYSTORE_PASSWORD` | The keystore password |
| `ANDROID_KEY_ALIAS` | `media-servarr-sync` |
| `ANDROID_KEY_PASSWORD` | The key password (the keystore password for a PKCS12 keystore) |

Keep a backup of the `.jks` file and its password outside GitHub. Android only installs an update signed with the same key, so if the key is lost, everyone has to uninstall the app and install it again.

A release is cut when changes reach `master`. The **Docker Build & Publish** workflow then calls the **Android** workflow, which attaches the APK. Run the **Android** workflow by hand with a tag (e.g. `v0.30.0`) to attach or replace the APK on an existing release.

### Building the app

```bash
cd android
./gradlew assembleDebug        # app/build/outputs/apk/debug/
./gradlew testDebugUnitTest    # unit and screenshot tests
```

`./gradlew assembleDev` builds the test build that CI publishes as **android-dev**. This needs JDK 17 or newer and the Android SDK with the API 37.2 platform. Point `ANDROID_HOME` or `android/local.properties` at the SDK. Pull requests that touch `android/` run lint, the tests and both builds; the debug APK and the screenshot-test renders are attached to the run.

---

## iPhone app

**Servarr Sync** for iPhone (iOS 17 or newer) is the same companion app as on Android:

- **History** — every sync with its episodes and quality tags, searchable, filterable to failures, with **Retry** on failed entries (or swipe left). A failure the server will retry on its own shows when
- **Failure alerts** — a push notification the moment a sync fails, with a **Retry** button that works from the lock screen. See [Failure alerts on iPhone](#failure-alerts-on-iphone)
- **Now Playing** — active Plex streams with artwork, progress and transcode details
- **Server** — Plex CPU and RAM with a short history, bandwidth, sync totals and the queue, updated every 5 seconds or when you pull down
- **Scan** — queue a scan of one folder, using the path as Sonarr or Radarr sees it, or a full scan of a library
- **Invites** — create, share, copy and revoke invite links with the dashboard's choices, and remove people who joined

### Install

The app is distributed through [TestFlight](https://testflight.apple.com). Install TestFlight from the App Store, then open the invite you were sent. New versions show up in TestFlight on their own; a build there lasts 90 days.

### Sign in

The same as on Android (see [Sign in](#sign-in)): the dashboard's address as the phone reaches it, then the admin username and password or **Sign in with Plex**. The Plex page opens inside the app, and the app signs you in as soon as you finish there. The first time you connect to a LAN address, iOS asks to let Servarr Sync find devices on your local network: allow it, or LAN addresses won't load. The token is kept in the iPhone's Keychain, and **Settings → Sign out** removes it from the server too. The device appears under the dashboard's **Settings → Connected apps** with the other apps, marked 🔔 Push once it has alerts on.

### Failure alerts on iPhone

iPhones can't check the server in the background the way the Android app does, so the server pushes alerts instead, through Apple's push service (APNs). Turn on **Settings → Notify me when a sync fails** in the app, then **Send test notification** to check it. Every failed sync is pushed to each iPhone that has alerts on, whatever `NOTIFY_ON` says.

The server needs an APNs key for that, set under **Settings → iPhone Push** on the dashboard or with the `APNS_*` variables:

1. In the [Apple Developer account](https://developer.apple.com/account/resources/authkeys/list) that publishes the app, open **Certificates, Identifiers & Profiles → Keys**, add a key with **Apple Push Notifications service (APNs)** enabled, and download the `.p8` file (Apple lets you download it only once).
2. Enter the key's **Key ID**, your **Team ID** (top right of the developer site), and the `.p8` file's text, or put the file in the data volume (or a Docker secret) and enter its path, e.g. `/data/AuthKey_ABC123DEFG.p8`. Paths outside `/data` and `/run/secrets` are refused.

**Apple only delivers a push sent with a key from the same team that signed the app.** A server can therefore send alerts to a TestFlight build only if it holds that team's key, which in practice means servers run by whoever publishes the build. To send alerts from your own server to a build from someone else's account, publish your own build (below) under your own team and bundle ID, and set `APNS_TOPIC` to that bundle ID. Everything else in the app works with any server.

### Publishing to TestFlight (maintainers)

Every release uploads a build to TestFlight: the **Docker Build & Publish** workflow calls the **iOS** workflow with the new tag, as it does for the Android APK. To send a branch to testers between releases, run the **iOS** workflow by hand with **Upload to TestFlight** ticked; it takes the version of the latest tag and a build number from the time. Without the secrets below the upload is skipped with a notice. One-time setup, which needs a paid [Apple Developer Program](https://developer.apple.com/programs/) membership:

1. In [App Store Connect](https://appstoreconnect.apple.com/apps), add a new iOS app with the bundle ID `io.github.johnfawkes.mediaservarrsync` (register the ID under *Certificates, Identifiers & Profiles → Identifiers* first if it isn't offered, with **Push Notifications** ticked).
2. Under **Users and Access → Integrations → App Store Connect API**, create a **Team key** with the **Admin** role (CI signs the app with Apple-managed certificates, which needs Admin) and download its `.p8` file.
3. Add these repository secrets under *Settings → Secrets and variables → Actions*:

| Secret | Value |
|---|---|
| `APP_STORE_CONNECT_KEY_ID` | The API key's Key ID |
| `APP_STORE_CONNECT_ISSUER_ID` | The Issuer ID shown above the list of keys |
| `APP_STORE_CONNECT_KEY` | The API key's `.p8` file: its text, or its base64 |
| `APPLE_TEAM_ID` | Your Team ID |

4. In App Store Connect's **TestFlight** tab, add yourself and anyone else on the team as internal testers; they get each build as soon as Apple has processed it. People outside the team need an external group, and Apple reviews the first build sent to one.

The API key is only for uploading. The APNs key for alerts is a different key (see above).

### Building the iPhone app

```bash
cd ios/ServarrKit && swift test       # models, API client and screen logic; also runs on Linux
cd ios && brew install xcodegen && xcodegen generate && open ServarrSync.xcodeproj
```

`ios/project.yml` defines the Xcode project; the generated `.xcodeproj` isn't committed. Running on a phone needs your own team under *Signing & Capabilities*. Pull requests that touch `ios/` run the ServarrKit tests and a simulator build on macOS.

---

## Endpoints

| Endpoint | Method | Auth | Description |
|---|---|---|---|
| `/webhook/sonarr` | POST | None | Sonarr webhook receiver |
| `/webhook/radarr` | POST | None | Radarr webhook receiver |
| `/` | GET / POST | Session | Sync tab — manual trigger, history, Now Playing, Server Stats |
| `/stats` | GET | Session | Stats tab: sync totals and the queue |
| `/invites` | GET | Session | Invite management tab |
| `/settings` | GET / POST | Session | View/edit config not pinned by an env var |
| `/invite/<token>` | GET | None | Public invite landing page |
| `/health` | GET | None | JSON health check + recent history |
| `/api/stats` | GET | None | Aggregate sync stats for dashboards |
| `/api/server-stats` | GET | Session | Plex server CPU, RAM, and bandwidth stats |
| `/api/history/<id>/retry` | POST | Session + CSRF | Queue a failed sync again (the Sync tab's ↻ Retry button) |
| `/settings/apps/<id>/revoke` | POST | Session + CSRF | Sign a device out of the Android or iPhone app (Settings → Connected apps) |
| `/api/v1/...` | GET / POST | Bearer token | The Android and iPhone apps' API. `/api/v1/info` and the sign-in routes need no token |

### Health response example

```json
{
  "status": "ok",
  "plex_connected": true,
  "rclone_enabled": false,
  "queue_depth": 0,
  "worker_alive": true,
  "recent_history": [
    {
      "ts": "2025-01-15T21:04:33+00:00",
      "label": "SONARR",
      "path": "/mnt/media/tv/Breaking Bad/",
      "status": "ok",
      "error": "",
      "duration_s": 43.2
    }
  ]
}
```

### Stats API (`/api/stats`)

Returns aggregate statistics suitable for a Homepage `customapi` widget.

```json
{
  "syncs": {
    "total": 142,
    "ok": 139,
    "failed": 3,
    "sonarr": 98,
    "radarr": 41,
    "manual": 3,
    "avg_duration_s": 18.4
  },
  "queue": { "depth": 0, "in_flight": 0 },
  "worker": { "alive": true },
  "last_sync": {
    "at": "2026-03-02T14:22:01+00:00",
    "status": "ok",
    "label": "SONARR",
    "path": "/mnt/media/tv/Breaking Bad/"
  },
  "retention_days": 7
}
```

Counts reflect the current `HISTORY_DAYS` retention window.

#### Homepage widget config

```yaml
- Media Servarr Sync:
    href: http://media-servarr-sync:5000
    widget:
      type: customapi
      url: http://media-servarr-sync:5000/api/stats
      refreshInterval: 30000
      mappings:
        - field: syncs.total
          label: Total Syncs
          format: number
        - field: syncs.ok
          label: Successful
          format: number
        - field: syncs.failed
          label: Failed
          format: number
        - field: queue.depth
          label: Queued
          format: number
```

---

## Common setups

### Direct disk / MergerFS / NFS (no rclone)

```env
USE_RCLONE=false
PLEX_URL=http://192.168.1.100:32400
PLEX_TOKEN=xxxx
SECTION_MAPPING={ "/mnt/media/tv": "1", "/mnt/media/movies": "2" }
```

Sonarr and Plex share the same paths inside Docker — no `PATH_REPLACEMENTS` needed.

### rclone VFS mount

```env
USE_RCLONE=true
RCLONE_RC_URL=http://rclone:5572
RCLONE_MOUNT_ROOT=/mnt/media
PATH_REPLACEMENTS={ "/data/tv": "/mnt/media/tv" }
RCLONE_PATH_REPLACEMENTS={ "/data/tv": "/mnt/media/tv" }
SECTION_MAPPING={ "/mnt/media/tv": "1" }
```

---

## Docker Compose (full stack with rclone on shared network)

```yaml
networks:
  media:
    external: true

services:
  media-servarr-sync:
    image: media-servarr-sync:latest
    networks:
      - media
    environment:
      USE_RCLONE: "true"
      RCLONE_RC_URL: http://rclone:5572
      # ... other vars
```

---

## Building locally

```bash
docker build -t media-servarr-sync .
```

---

## Project Statistics

<p align="center">
  <img
    src="https://repobeats.axiom.co/api/embed/d9620664a2837e2c06089abf81eda12ba75dac95.svg"
    alt="Repobeats analytics"
  />
</p>

<p align="center">
  <a href="https://www.star-history.com/#JohnFawkes/Media-Servarr-Sync&type=date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=JohnFawkes/Media-Servarr-Sync&type=date&theme=dark" />
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/svg?repos=JohnFawkes/Media-Servarr-Sync&type=date" />
    <img alt="Star History Chart" src="https://api.star-history.com/svg?repos=JohnFawkes/Media-Servarr-Sync&type=date" />
  </picture>
  </a>
</p>

---

## License

MIT
