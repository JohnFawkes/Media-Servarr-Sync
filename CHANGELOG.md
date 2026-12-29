# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Added
- **iPhone app** — Servarr Sync for iOS 17 and newer, distributed through TestFlight, with the Android app's tabs: History with Retry, Now Playing, Server, Scan and Invites, plus password or Plex sign-in. Each release uploads a build to TestFlight once the App Store Connect secrets are set (see *iPhone app* in the README).
- **Failed syncs as iPhone push notifications** — add an Apple push (APNs) key under *Settings → iPhone Push* (or `APNS_KEY_ID`, `APNS_TEAM_ID`, `APNS_AUTH_KEY`) and turn on alerts in the iPhone app. Each failure is pushed straight away, with a **Retry** button on the notification. The app has **Send test notification**, and *Settings → Connected apps* marks devices that get alerts.

---

## [v0.33.0] - 2026-12-13

### Added
- **Auto retry for failed syncs** — switch it on with `AUTO_RETRY=true` or under *Settings → Auto Retry*. A failed sync is scanned again on its own `AUTO_RETRY_DELAY` after it failed (`15m` by default, at least `1m`), up to `AUTO_RETRY_ATTEMPTS` times (`3`, at most 10), each waiting the same delay. The failed entry shows when the next try is due, e.g. `↻ auto-retry at 14:05 (1/3)`, **↻ Retry** still works straight away, and automatic retries are marked `auto-retry` in the history. It stops once a later sync of the same folder succeeds, and doesn't rescan failures from more than a day before their retry was due. The app's history API reports `auto_retry` and `auto_retry_at`.

### Changed
- Fix(deps): update android dependencies to v3.7.0
- Update dependency apprise to v2.4.0

---

## [v0.32.1] - 2026-12-03

### Fixed
- **Signing in with Plex in the Android app never finished** — while the Plex page is open in the browser, Android pauses the app and can cut off its network. The app took the first failed check as final and stopped waiting, so finishing on the Plex page didn't sign you in. It now keeps waiting through those failures and checks the moment you come back to the app. The waiting screen says to return to the app after signing in, since the Plex page doesn't close by itself, and has **Open the Plex page again** in case the tab was closed early.

---

## [v0.32.0] - 2026-12-03

### Added
- **Update the Android app from inside it** — **Settings → App updates → Check for updates** looks for a newer version on GitHub. **Download and install** downloads it, with progress in the app and the notification shade, then opens Android's installer; the first time, Android asks you to let the app install apps. If the download fails, **Download in browser** gets the same file. The released app follows releases that have an APK attached, and **Servarr Sync Dev** follows the newest android-dev test build.

---

## [v0.31.1] - 2026-12-03

### Changed
- Fix(deps): update android dependencies

---

## [v0.31.0] - 2026-12-03

### Added
- **Invites in the Android app** — a new **Invites** tab lists every invite with its status, uses, libraries, permissions and the people who joined. Create one with the same choices as the dashboard, then send it with **Share** or **Copy**. Revoke a link, or remove someone, after confirming. The **Now Playing** tab is labelled **Playing** in the bottom bar to make room.
- **Public URL setting for invite links** — `PUBLIC_URL` (Settings → Onboarding Links) is the address people outside your network use to reach the server. Invite links on the dashboard and in the app use it, so a link still works when you made it from the app or opened the dashboard on a LAN address. Unset, links keep using the address you're connected to, and the app says when they'd only work locally.
- **Pull to refresh on the app's Server tab** — pull down to update the Plex CPU, RAM and bandwidth figures, sync totals and queue straight away instead of waiting for the next automatic update, which comes every 5 seconds.
- **Stats tab on the web dashboard** — the sync totals and queue from the app's Server tab: syncs in the history window (OK, failed, and how many came from Sonarr, Radarr or a manual scan), the average sync time, and what's queued, in flight or deferred. It updates every 5 seconds and warns when the sync worker has stopped. The tab bar now wraps onto a second line on narrow phones instead of pushing **Logout** off the screen.

### Changed
- Invites created within the same second are now listed newest first, consistently.

---

## [v0.30.0] - 2026-12-02

### Added
- **Android companion app** — a native app, **Servarr Sync**, for Android 8.0 and newer. It shows sync history with the same episode and quality tags, search and a failures filter, and **↻ Retry** on failed entries. It can notify you when a sync fails, with a Retry button on the notification; the app checks about every 15 minutes. It also has Now Playing, Plex CPU, RAM and bandwidth, and scans of a folder or a whole library. Sign in with the admin username and password, or with Plex (only the account the server is connected to). Plain `http://` addresses and certificates from your own CA work. From this release on, each GitHub release has a signed APK attached. See *Android app* in the README.
- **Android test builds from `dev`** — every change to the app on `dev` replaces an **android-dev** pre-release, so one link always downloads the newest build and it can be installed straight from a phone. It installs as **Servarr Sync Dev**, beside the released app, and updates in place once the release signing secrets are set.
- **Connected apps on the Settings page** — every device signed in to the app is listed with when it was last used and from which address, and can be signed out from there. Each device has its own token, and the server stores only a hash of it. Signing in from the app is refused for up to 10 minutes after 10 failed attempts from one address.

---

## [v0.29.1] - 2026-11-30

### Fixed
- **TV syncs failed, and blocked the queue, on long-running shows** — after scanning, the app asked Plex to analyze the item it had found, which for TV is the whole show, so one new episode of a series like The Simpsons made Plex analyze 750+ episodes. That outlasted `PLEX_TIMEOUT`, and the timeout was treated like a failed scan: the folder was rescanned twice more and the sync was finally recorded as failed, even though Plex had already picked the episode up. With a 300s timeout that held the sync queue for about 17 minutes. Only the episodes a sync imported are analyzed now, once, after the scan; a manual scan, or an episode Plex hasn't added yet, is left to Plex's own media analysis. A failed or slow analysis is logged and no longer fails the sync. Each finished sync is also logged (`[DONE] Synced` or `[DONE] Failed`), so the log shows when it completes.
- **A failure fixed by a retry still looked failed** — the Sync tab showed `↻ retried` on the original entry whatever the retry's result, so a successful retry left a red entry behind. The original now shows the outcome: `✓ fixed by retry` with a hollow green dot, or `✗ retry failed`, and `↻ retrying…` while it runs. Retrying a failed retry carries the link back to the original failure, so it shows as fixed once any retry in the chain succeeds.

### Changed
- Update github/codeql-action action to v4.39.5
- Update softprops/action-gh-release action to v3.0.5
- Update sigstore/cosign-installer action to v4.1.4
- Update dependency sigstore/cosign to v3.1.6

---

## [v0.29.0] - 2026-11-22

### Added
- **Retry a failed sync from the Sync tab** — every failed entry in the history now has a **↻ Retry** button, whether it covers a single episode or a whole batch. It scans the same folder again with the same episode, quality, profile and custom-format details, starts straight away instead of waiting out `WEBHOOK_DELAY` or the `SYNC_COOLDOWN` that a failure also sets, and shows up in the history marked `retry`; the original entry then reads `↻ retried` instead of offering the button again. The retry goes through the same path mapping as the original webhook, so history now also stores the path exactly as Sonarr/Radarr sent it: feeding the stored, already-mapped folder back through `PATH_REPLACEMENTS` could rewrite it a second time. Failures recorded before this version can still be retried from their folder, except with rclone enabled, where the original path is needed; queue those from *Trigger path scan*.

---

## [v0.28.0] - 2026-11-22

### Added
- **Choose how Notifiarr is sent, and the emoji in front of the tag** — Apprise puts a fixed 👉 in front of every Notifiarr tag and also repeats the tag inside the message, with no option to change either. A new `NOTIFIARR_DELIVERY` setting keeps that as the default (`apprise`), or sends `notifiarr://` targets straight to Notifiarr's API (`direct`). Direct delivery uses `NOTIFIARR_MENTION_EMOJI` in front of the tag instead (any emoji or short text, or nothing), shows the tag only once, and labels the message `Media Servarr Sync` instead of `Apprise`. Both modes take the same URL and API key and ping the same way. Notifiarr targets now also work when Apprise isn't installed, where they used to be rejected as unsupported.

### Changed
- Update dependency apprise to v2.3.0

## [v0.27.1] - 2026-11-22

### Fixed
- **Tags never pinged anyone through Notifiarr** — `NOTIFY_MENTION` treated a `notifiarr://` target as a service with no mention support, so `user:` and `role:` tags were dropped before the message was sent, and even a mention written as `<@id>` was stripped. Notifiarr posts to Discord through its own bot, and it only pings the user and role it finds written in Discord syntax, so the notification arrived but notified nobody. Notifiarr targets now get Discord syntax. Notifiarr pings at most one user and one role per message (the first of each you list); it has no ping for `@everyone` or `@here`, which appear in the message as text only. The Save & Send Test button was never the problem: a test always carries the tag.

## [v0.27.0] - 2026-11-22

### Added
- **Tag someone in notifications** — a new `NOTIFY_MENTION` setting adds a mention to the notification so a failed sync actually gets attention instead of sitting unread in a channel. Written in a portable shorthand (`@everyone`, `@here`, `user:<id>`, `role:<id>`, or plain text, space- or comma-separated) and rendered in each target's own syntax, so one setting works even when notifying Discord and Slack at once; markup already written for a service is passed through untouched. Raw ids are dropped for services with no mention support, so a bare `<@123>` never shows up as clutter in an ntfy push. On Discord the tag is also sent as the message's top-level content, because a mention that appears only inside an embed is displayed but notifies nobody. `NOTIFY_MENTION_ON` selects `error` (failures only, the default) or `all`; a **Save & Send Test** always includes the tag so it can be verified.

### Fixed
- **Non-ASCII username or password crashed the login page** — the constant-time comparison added in v0.25.0 used `secrets.compare_digest` on text, which raises `TypeError` for any character outside ASCII, so submitting `josé` or `pässwörd` returned HTTP 500 instead of logging in or being refused. Credentials are now compared as UTF-8 bytes.

### Security
- **Login cookie is now `Secure` over HTTPS** — the session cookie never carried the `Secure` attribute, so a browser would send it over plain HTTP too, where anyone on the path could read it and take over the admin session. A new `SESSION_COOKIE_SECURE` setting decides it per request: `auto` (the default) marks it `Secure` exactly when the page was served over HTTPS — directly or as reported by a reverse proxy's `X-Forwarded-Proto` — so an HTTPS domain is protected with no configuration while plain `http://` on the LAN keeps working; `always` and `off` are also available. Waitress was silently deleting `X-Forwarded-Proto` before the app saw it, so it now passes proxy headers through without trusting any of them. It deliberately does not let waitress rewrite the request scheme: that turns on Flask-WTF's strict Referer check, which would fail every login behind a proxy that rewrites `Host` (as nginx does by default). The Settings page refuses `always` while you're on plain HTTP, since the browser would discard the cookie and lock you out.
- **Remaining workflow expressions moved out of shell and script bodies** — follow-up to the branch-name fix in #196, which closed the two `github.head_ref` sites but left the same pattern elsewhere. Every `${{ }}` context expression that was still interpolated directly into a `run:` or `github-script` body now arrives through step-level `env:` and is referenced as a quoted variable, so nothing in the workflows is parsed as code any more. Only one site was a genuine injection path: the screenshot step's `git push origin HEAD:${{ github.head_ref || github.ref_name }}`, unquoted and PR-controllable, in a job holding `contents`, `packages` and `id-token` write — currently disabled with `if: false`, but one edit from live. The others were not exploitable given where their values come from (an integer-built version string, a charset-restricted tag, a workflow constant, Docker metadata output), and were converted so the rule is uniform and checkable rather than resting on per-site provenance arguments. `git checkout ${{ github.ref_name }}` was also fully unquoted, so a ref containing a space would have been split into two arguments. zizmor reports 6 template-injection findings before and none after; behaviour on real values is unchanged.
- **Admin password is no longer stored in plain text** — a password set during first-run setup or on the Settings page was written to `/data/settings.db` as-is, and the Settings page sent it back to the browser in the page source, so anyone with a copy of the volume, a backup of it, or a glance at view-source had it. It's now stored as a salted scrypt hash, and an existing plaintext password is converted automatically on first start; nothing needs to be re-entered. The Settings field is never pre-filled, and leaving it empty keeps the current password. A password with leading or trailing spaces is now kept exactly as typed, where Settings used to trim it into one that could never be entered at login. `MANUAL_PASS` set in `.env` is used as written and never rewritten; it can now also hold a hash, generated with the command in the README. `.env.example` no longer pins `MANUAL_PASS=changeme`, which locked every new install to a publicly known password the UI couldn't change. **Rolling back to an older version:** it can't read the hash, so the saved password will be refused — set `MANUAL_PASS` in `.env` and restart to get back in.
- **Image scanners flagged vulnerable urllib3, msgpack and setuptools** — none of these come from the app's own dependencies. They are copies bundled inside `pip` itself, both the base image's system pip (urllib3 2.7.0, msgpack 1.1.2) and the venv's pip, and even the newest pip still bundles setuptools 70.3.0. pip is only needed while the image is being built, so it is now uninstalled from both the venv and the system Python once the requirements are in. This clears the 7 open Trivy alerts. The app's own urllib3 (pulled in by `requests`) is unaffected and at a fixed version.
- **GitHub Actions pinned to commit SHAs** — every `uses:` referenced its action by a tag such as `@v7`, which the action's owner (or anyone who compromises their repository) can move to different code at any time; the workflows would then run it with their own permissions, including `packages` and `id-token` write. All 22 references across the six workflows are now pinned to the exact commit their tag pointed at, with the version kept as a comment (`@3d3c42e… # v7.0.1`), so what runs is unchanged. Renovate's `helpers:pinGitHubActionDigestsToSemver` preset keeps the digests and comments current and pins any new action added later.

### Changed
- Update dependency apprise to v2.2.0
- Update sigstore/cosign-installer action to v4.1.3
- Update dependency apprise to v2.1.0
- Update python docker tag to v3.15
- Update dependency apprise to v2
- Update dependency python-dotenv to v1.2.4
- Update dependency plexapi to v4.18.3

## [v0.26.0] - 2026-09-10

### Security
- **Logged-in pages could be cached and replayed after logout** — responses carried no `Cache-Control` header at all, so any caching layer in front of the app (nginx `proxy_cache`, Nginx Proxy Manager, a Cloudflare "Cache Everything" rule) was free to store a rendered, authenticated page and serve it back later. The visible symptom was appearing to be logged straight back in after logging out and revisiting the site; the same cached page was also served to visitors who had never signed in at all, exposing sync history, media paths and Now Playing details. Every response now defaults to `no-store, no-cache, must-revalidate, private`, which also stops browsers reusing an authenticated page for history navigations. Endpoints that intentionally cache — the artwork proxy, the map-tile proxy and static files — set their own `Cache-Control` and are unaffected.

## [v0.25.0] - 2026-09-10

### Added
- **Notifications** — a new `NOTIFY_URLS` setting sends a summary of each finished sync to one or more targets, so a failed scan no longer goes unnoticed until someone opens the dashboard. Delivery goes through [Apprise](https://github.com/caronc/apprise/wiki), so Discord, Telegram, Slack, ntfy, Gotify, email, Matrix, Pushover and 100+ other services work by URL (`discord://…`, `tgram://…`, `mailto://…`), as do raw Discord/Slack/ntfy webhook URLs. Failures are sent with raised priority and shown red in Discord. Any other `http(s)://` URL — plus bare Gotify `/message?token=` URLs — is handled directly, receiving the full result as a structured JSON POST: status, path, episode, quality, profile, custom formats, duration and error. Targets are comma- or newline-separated and delivered independently, so one dead webhook doesn't stop the rest; `NOTIFY_ON` selects `error` (failures only, the default), `all`, or `off`. Delivery runs on a background thread so a slow or unreachable target never delays a scan, and the Settings page has a **Save & Send Test** button that saves and then notifies every configured target. Targets are validated on save, and are redacted to scheme and host everywhere they're logged or displayed, since these URLs embed tokens. Apprise is an optional dependency — without it, plain webhooks and raw Discord/Slack/Gotify/ntfy URLs still work.

### Fixed
- **A sync recorded success when Plex was unreachable** — `sync_worker` guarded the whole scan with `if plex_instance:`, so when `get_plex()` couldn't connect the scan was skipped and the task was still written to history as `ok`. A Plex outage therefore filled the history with green rows for folders that were never scanned, and — under the default `NOTIFY_ON=error` — sent no alert at all. An unreachable Plex is now recorded as a failure, including when a reconnect during the timeout-retry loop fails.
- **`:dev` Docker tag disappearing after release builds** — the old `cleanup-packages.yml` workflow deleted "untagged" GHCR package versions after every master build, but `actions/delete-package-versions`' untagged detection doesn't reliably account for multi-arch images (a tagged manifest index's per-platform child manifests are technically untagged versions of their own), so it could delete a manifest a live tag still pointed to — breaking `docker pull ...:dev` with "manifest unknown" right after a release. The workflow has been replaced: it now only runs when a PR closes, and only deletes the single, exact GHCR package version matching that PR's own preview image tag (built by `pr-docker.yml`), found by precise tag match — it can no longer touch `dev`, `latest`, or any versioned release tag.
- **Path prefixes matched mid-segment, scanning the wrong Plex library** — `PATH_REPLACEMENTS`, `RCLONE_PATH_REPLACEMENTS` and `SECTION_MAPPING` all compared prefixes with a plain "starts with" test, so a mapping for `/mnt/media/tv` also matched `/mnt/media/tv4k/...` and `/mnt/media/tvarchive/...`. Anyone with sibling libraries sharing a name prefix (a very common `tv` / `tv4k` split) had those paths silently rewritten to the wrong location, or handed to the wrong Plex section ID. Prefixes now only match on a path-segment boundary.
- **A non-numeric `HISTORY_DAYS` bricked the container** — `load_config()` runs at import, so a value like `seven` saved from the Settings page raised `ValueError` before the app could start, leaving a crash-looping container and no UI to correct it from. All numeric config now falls back to its default instead of raising.
- **HTTP 500 on non-numeric page/form input** — `/?page=abc` and non-numeric `duration_days` / `max_uses` / `link_expires_days` on `/invites/create` crashed the request instead of falling back to a sane default.
- **History retention change needed a restart** — `HISTORY_DAYS` was read once when the history store was constructed, so editing it on the Settings page had no effect until the process restarted. The retention window is now updated on config reload.
- **Settings page saved partial forms** — fields were written to the database one at a time, so an invalid JSON value halfway down persisted every field above it and then skipped the `load_config()` reload, leaving the stored settings and the running config out of sync. The whole form is now validated before anything is written, and duration, whole-number and choice fields are validated too (a typo'd `WEBHOOK_DELAY` used to silently become `0`).
- **Deferred scans dropped their accumulated metadata** — when a cooldown expired before its deferred-scan timer fired, a newly arriving webhook queued its own task and the timer then discarded the deferred one, losing the episode/quality/custom-format info merged into it. The pending task is now folded into the new one.
- **Duplicate episodes in merged batch webhooks** — `_merge_episode_counts` built its seen-episode index once and never updated it while appending, so two files for the same episode could both be recorded.
- **Login ignored the page you came from** — `requires_auth` passed a `next` parameter that the login handler never read, so you always landed on the Sync tab. The original destination is now restored after signing in (relative same-site paths only, so it can't be used as an open redirect).
- **Unbounded geo-IP cache** — `/api/geoip` cached every looked-up address forever; it's now capped at 512 entries with oldest-first eviction.

### Security
- **Plex sign-in accepted any PIN id** — `/auth/plex/poll` and `/api/plex/token/poll` polled whatever plex.tv PIN id the caller passed. On an instance that hadn't been connected to Plex yet, walking PIN ids could land on a PIN another Plex user had just claimed and bootstrap that token into an admin session. PINs are now bound to the browser session that created them and are single-use.
- **Login credentials compared with `==`** — the username and password checks are now constant-time (`secrets.compare_digest`), so response timing can't be used to probe them.

## [v0.24.0] - 2026-07-15

### Fixed
- **Settings page refresh icon off-center** — the Plex server discovery refresh icon used a Unicode "⟳" glyph, which rendered visibly off-center within its circular button depending on font/browser. Replaced with an inline SVG icon (also used in the hint text next to it) that's precisely centered regardless of rendering environment.

### Added
- **Remember me on login** — a "Remember me" checkbox on the login page makes the session cookie persistent (~31 days) instead of expiring when the browser closes.
- **Sign in with Plex** — a "Sign in with Plex" button on the login page uses Plex.tv's PIN-based OAuth flow (no password entry), and bootstraps `PLEX_TOKEN` automatically on first sign-in if it isn't already configured. Once a server owner is configured, only that same Plex account can sign in this way.
- **Settings page** — a new `/settings` page lets you view and edit every configurable value (Plex, Sonarr/Radarr, rclone, timing, path mappings, manual UI login, onboarding links) from the web UI instead of only via `.env`. Values already set via environment variables are shown locked/read-only (env always wins); anything else is editable and persisted to a new `/data/settings.db`, taking effect immediately without a restart. A small refresh button next to the Plex URL field looks up Plex Media Servers linked to the signed-in/entered Plex account and lists them in a dropdown to pick from.
- **Get Token via Plex Sign-In (Settings page)** — a button next to the Plex Token field on the Settings page runs the same Plex.tv PIN sign-in flow used on the login page and fills in the token directly, no manual copy/paste needed.
- **First-run onboarding wizard** — until a Plex token is configured, hitting the web UI for the first time shows a setup wizard instead of a bare login form: an optional step to replace the default admin password (skipped if it's already been changed or is pinned by `MANUAL_PASS`), and a step to connect Plex via "Sign in with Plex" or a manual URL/token entry. A "Skip for now" link is always available.

### Changed
- Update dependency python-dotenv to v1.2.3
- Update dependency sigstore/cosign to v3
- Update dependency sigstore/cosign to v2.6.5
- **Settings page Plex server discovery** — only lists Plex Media Servers the signed-in account owns/administers, not ones it's merely been invited to as a friend/shared user. The refresh icon is bigger and Plex-amber colored, and a visible hint line now explains what it does instead of relying on a hover tooltip alone.

### Fixed
- **compose.yaml env vars silently overriding the Settings page** — nearly every `environment:` entry used `${VAR:-default}`, so even when a value was never set in `.env`, Docker Compose baked the hardcoded default into the container's real environment. The app then saw that as "set via environment" and permanently locked the field in the Settings page, regardless of whether the user had actually configured anything. The `environment:` block has been removed entirely — `env_file: - .env` already loads every app setting directly with no interpolation or defaults, so leaving a value unset in `.env` now correctly leaves it editable in Settings.

### Security
- **liblzma5 DoS (CVE-2026-34743)** — the Docker image now runs `apt-get upgrade` during build so security patches for packages already present in the base image (not just ones this project installs directly) are picked up, fixing a medium-severity buffer-overflow DoS in `liblzma5` flagged by Trivy.

## [v0.23.3] - 2026-07-06

### Fixed
- **Webhook events silently dropped during bursty imports** — when a batch of episodes for the same show folder arrived within the `SYNC_COOLDOWN` window following a just-completed scan, those follow-up webhook events were dropped outright instead of triggering a scan, so newly imported episodes could go unscanned in Plex until a manual full library scan days later. Events arriving during cooldown are now deferred and automatically queued (merging episode/quality info, same as in-flight dedup) once the cooldown expires, instead of being discarded. `/api/stats` now also reports a `queue.deferred` count.

## [v0.23.2] - 2026-07-06

### Fixed
- **Episode tooltip clipping on mobile** — the episode-count badge's hover/tap tooltip was anchored to the right edge of the badge, which regularly pushed it off the left edge of the screen on narrow viewports since the badge can sit anywhere along the history row. On screens ≤600px wide, the tooltip now centers on the viewport (fixed position, capped at 92vw/80vh with scrolling for long lists) instead of anchoring to the badge, so it's never clipped regardless of where the badge is.

## [v0.23.1] - 2026-07-02

### Fixed
- **Now Playing mini player map** — the location map was hidden when the Now Playing card was in the left-sidebar layout on wide displays. It now renders at the bottom of each session card, spanning the full card width.

### Changed
- Update dependency PlexAPI to v4.18.2

---

## [v0.23.0] - 2026-07-01

### Added
- **Server Stats sidebar** — live CPU % and RAM % sparkline charts (System vs Plex, two lines each) plus current LAN/WAN bandwidth, shown on the Sync tab. Polls every 30 s with a manual refresh button. On wide viewports (enough room to the right of the main column) the card pins as a fixed right sidebar (490 px); otherwise it sits inline. Rolling 20-point history buffer with pure-canvas sparklines — no external chart library.
- **Full Library Scan on Sync tab** — library section picker and Scan button are now on the Sync tab.
- **Now Playing left sidebar** — on wide viewports with enough room to the left of the main column, the Now Playing mini-card and the tag legend both pin as a fixed left sidebar (490 px, aligned with the stats sidebar top). The legend sits first; Now Playing is positioned dynamically below it. Both collapse back to their normal inline positions on narrower screens.

### Removed
- **Now Playing tab** — the dedicated `/now-playing` route and `now_playing.html` template have been removed. All functionality has migrated to the Sync tab: the Now Playing mini-card (active streams) was already there; Server Stats and Full Library Scan have been added this release.

### Fixed
- **Now Playing sidebar overlap on desktop** — the wide-desktop sidebar layout switched on at a fixed `1440px` viewport-width breakpoint, which could overlap main-column cards when a browser sidebar, split-screen window, or devtools panel reduced available space. Layout is now controlled by JS that measures actual room beside the shell on each side independently.
- **Episode tooltip viewport clip** — on history rows with very long file names, the `.ep-tooltip` hover card extended past the right edge of the viewport. It now anchors to the right side of the badge and extends leftward, with `max-width: min(640px, 90vw)`.
- **Server Stats first-poll blank chart** — sparklines showed nothing for the first 30 s because a single data point triggered an early-return guard. A lone value is now padded to two identical points so a flat baseline renders immediately.

### Changed
- **Tag legend** — restyled from a narrow vertical list (160 px) to a wider horizontal pill row (490 px) that wraps at two rows. Labels are single-line; the episode-count badge example is shown inline alongside the other swatches.
- Update astral-sh/ruff-action action to v4
- Update actions/github-script action to v9

---

## [v0.22.0] - 2026-06-30

### Added
- **CI linting** — a `ruff` GitHub Actions workflow now runs on Python file changes to catch syntax errors and unused imports.
- **Plex update notifier** — when Plex Media Server has an update available, a warning box appears next to the Tag Legend on desktop and below it on mobile. The notification is dismissed per-version and the check is cached server-side for 1 hour (`/api/plex-update`).
- **Now Playing sidebar on wide desktop** — on viewports ≥1440px, the Now Playing mini-card on the Sync tab relocates to a larger fixed sidebar on the right, freeing up vertical space at the top of the main column. Falls back to the existing inline position below that width.

### Fixed
- **Mobile tag legend** — the Tag Legend (quality profile, quality, custom format badges) was hidden on screens narrower than 1000px. It now renders as an inline horizontal row above the filter bar on mobile, replacing the desktop fixed sidebar which had no room on small screens.
- **Touch device legend hint** — the legend's interaction hint now reads "Tap for details" on touch-primary devices (detected via `hover: none` media query) instead of "Hover for details".
- **Mobile Now Playing map** — a CSS source-order bug caused the per-session location map on the Now Playing page to stay visible (squeezed tall and skinny) on screens narrower than 700px instead of being hidden.
- **Mobile Now Playing layout** — the session poster was rendered at its full desktop size (80×120) on narrow screens, overflowing its 64px-wide grid column and overlapping the title/info text. The poster now scales down to fit on mobile and is nudged left for tighter alignment with the info column. The location map, previously hidden below 700px, now renders full-width beneath the poster/info row instead of being removed.
- **Plex update notifier showing on the wrong tab** — the notifier box lives outside the PJAX-swapped content area, so navigating away from the Sync tab left it visible on Now Playing/Invites instead of hiding it. It's now explicitly hidden when leaving the Sync tab, matching the existing Tag Legend / back-to-top behavior.

---

## [v0.21.2] - 2026-06-28

### Security
- **Map tile disk cache** — the `/api/maptile` proxy now writes validated tiles to a 24-hour disk cache (`/data/tile_cache/`) and serves subsequent requests directly from the filesystem. Upstream content (derived from user-supplied tile coordinates) is never forwarded directly to the HTTP response, fully eliminating the reflected-content vector (CodeQL CWE-79 / alert #14). PNG magic-byte validation (`\x89PNG\r\n\x1a\n`) is enforced before any tile is written to cache.

### Changed
- **Release sync-back now uses merge commit** — the post-release CHANGELOG sync from master back to dev now uses `git merge --no-ff` instead of a file copy, making the release commit an ancestor of dev and preventing 3-way merge collisions on subsequent dev→master PRs.

---

## [v0.21.1] - 2026-06-28

### Security
- **Map tile proxy content-type validation** — the `/api/maptile` route now rejects upstream responses whose `Content-Type` is not `image/*` and sets `X-Content-Type-Options: nosniff` on all tile responses, preventing a compromised or MITM'd upstream from injecting HTML/JS into a proxied response (CodeQL CWE-79 / alert #14).

---

## [v0.21.0] - 2026-06-28

### Added
- **Plex server stats on Now Playing page** — a new Server Stats card shows live rolling line charts for CPU % and RAM %, each with two lines: **System** (host) and **Plex process**. Charts poll `/statistics/resources` every 10 s and display a 5-minute / 30-point rolling window. Current LAN, WAN, and total bandwidth from `/statistics/bandwidth` is shown below the charts. Chart.js 4.4.4 is bundled locally under `static/chart.min.js` (no CDN dependency). A new `/api/server-stats` route (session-authenticated) proxies both Plex endpoints.

### Fixed
- **HW Transcode now labelled correctly** — streams that use hardware transcoding (where Plex sets `transcodeHwEncoding` or `transcodeHwRequested`) now display as **HW Transcode** instead of the generic **Transcode** in the Now Playing stream quality row.
- **Audio transcode now shown separately** — when video and audio decisions differ (e.g. video Direct Stream + audio Transcode), the quality row now shows both, e.g. `Direct Stream · Audio Transcode`, matching the Plex dashboard behaviour.
- **Server stats card blank after PJAX navigation** — when `manual_ui.html` was the outer shell (e.g. after a hard refresh on the Sync tab), navigating to Now Playing via PJAX never loaded `chart.min.js`, so `new Chart()` failed silently. Fixed by dynamically loading `chart.min.js` in the `page-init` script when `Chart` is not yet defined.
- **Tag legend missing after navigating from Now Playing → Sync** — `now_playing.html`'s PJAX handler lacked the legend/back-to-top hide-and-restore logic present in `manual_ui.html`. Added the same show/hide behaviour so the legend reappears correctly on every return to the Sync tab.
- **Server stats chart lines only visible after first 10-second poll** — Chart.js draws nothing for a single data point when `pointRadius` is 0 (a line segment requires 2 points). Charts are now seeded with a `null` placeholder on init so the first real fetch immediately produces a visible line.

---

## [v0.20.1] - 2026-06-27

### Fixed
- **Per-episode tags now render for batch downloads** — when Sonarr sends a single webhook with multiple files in `episodeFiles` or `renamedEpisodeFiles`, each file's quality is now stored individually in the rich episode object rather than being merged into a flat tag row. Custom formats from the same release are shared across all files in the batch.
- **Episode badge tooltip shows per-file quality and format tags** — hovering the yellow episode-count badge now displays each filename alongside its own quality and custom-format pills inside the popup, instead of expanding into separate rows below the folder path. The flat merged tag row below the folder is unchanged.
- **Single-episode rich records no longer show as a tooltip badge** — a template condition bug caused single-file rich episode records to render the dict repr inside the tooltip; they now display as a plain inline filename as intended.
- **Tag legend redesigned** — wider panel, larger text, a divider, and a live example `2 episodes` badge above the tooltip hint so users immediately know what to hover.

---

## [v0.20.0] - 2026-06-27

### Added
- **Automated cleanup of untagged container versions** — a new workflow deletes untagged GHCR image layers after each release build and on a weekly schedule, keeping the package registry tidy.
- **CHANGELOG sync from master back to dev after release** — the release workflow now cherry-picks the CHANGELOG promotion commit back onto `dev` immediately after stamping a version on `master`, so `dev` never retains stale `[Unreleased]` content from a previous release.

### Fixed
- **Docker build warnings silenced** — `DEBIAN_FRONTEND=noninteractive` suppresses debconf frontend noise during `apt-get`; pip dependencies are now installed into a virtualenv (`/app/.venv`) rather than the system Python, eliminating the root-user pip warning and properly isolating app dependencies.
- **`workflow_dispatch` now triggers CHANGELOG promotion and release creation** — the promote step and all release steps were conditioned on `github.event_name == 'push'` only, so manually-triggered runs skipped the entire release flow. Added `|| github.event_name == 'workflow_dispatch'` to all six conditions.

---

## [v0.19.0] - 2026-06-27

### Added
- **Per-episode quality and format tags in sync history** — when multiple episodes for the same show folder are deduplicated into one sync entry, each file now shows its own quality and custom-format badges beneath its filename. Differences between files (e.g. dual-audio vs Japanese-only, different quality tiers) are immediately visible rather than being merged into a single flat tag row. Older history records continue to render as before.

---

## [v0.18.0] - 2026-06-27

### Fixed
- **Movie filename missing from sync history** — Radarr webhooks were not storing the movie filename in history, so the sync entry showed only the folder path. The filename is now extracted from `movieFile.relativePath` and displayed below the path, consistent with Sonarr episode entries.

---

## [v0.17.0] - 2026-06-27

### Added
- **PR auto-labeling** — PRs touching Docker-related files are automatically labelled `docker`; labelled PRs trigger a Docker image build and post a comment with the image tag for testing.

### Fixed
- Back-to-top button flash on PJAX navigation — the PJAX handler now hides `#back-to-top` before swapping the stylesheet, eliminating the brief unstyled flash.
- Self-hosted IBM Plex fonts — Google Fonts `@import` replaced with locally served woff2 files under `/static/fonts/`, eliminating load failures behind reverse proxies or bot-protection layers (e.g. Anubis).
- Replace CDN Leaflet with local `/static/` bundle in `invites.html`.
- Resolve label accessibility issues and remove unused Leaflet import from the Invites page.
- Remove manifest link tags to stop Anubis-caused console spam.
- Add `pull-requests: write` permission for the PR image-comment step in CI.

---

## [v0.16.3] - 2026-06-27

### Fixed
- Bundle Leaflet JS and CSS locally to fix blank map boxes on the Now Playing page.

---

## [v0.16.2] - 2026-06-27

### Fixed
- Restore correct `ipinfo.io` request URL — `urllib.parse.quote()` was percent-encoding dots in IPv4 addresses, breaking all geolocation lookups.

---

## [v0.16.1] - 2026-06-26

### Fixed
- Block all non-global IP addresses in `/api/geoip` (loopback, private, link-local, multicast) and construct the upstream URL safely to prevent SSRF.
- Remove sync history from the unauthenticated `/health` endpoint to prevent path disclosure.

### Changed
- Dependency update: `actions/checkout` → v7.

---

## [v0.16.0] - 2026-05-26

### Added
- **PWA support** — the app ships a web app manifest so it can be installed to the home screen on Android and iOS like a native app.

### Changed
- Dependency updates: `sigstore/cosign-installer` → v4.1.2; `aquasecurity/trivy-action` → v0.36.0; `softprops/action-gh-release` → v3.

---

## [v0.15.10] - 2026-05-15

### Changed
- Dependency update: `requests` → v2.34.2.

---

## [v0.15.9] - 2026-05-14

### Changed
- Dependency update: `requests` → v2.34.1.

---

## [v0.15.8] - 2026-05-12

### Changed
- Dependency update: `requests` → v2.34.0.

---

## [v0.15.7] - 2026-04-26

### Fixed
- FD exhaustion crash — file descriptors leaked on connection errors; fixed with explicit `response.close()` calls.
- GeoIP requests upgraded from HTTP to HTTPS.

---

## [v0.15.6] - 2026-04-24

### Changed
- Dependency update: `flask-wtf` → v1.3.0.

---

## [v0.15.5] - 2026-03-31

### Changed
- Dependency update: `requests` → v2.33.1.

---

## [v0.15.4] - 2026-03-26

### Changed
- Minor internal adjustments (no user-facing changes).

---

## [v0.15.3] - 2026-03-26

### Changed
- Dependency update: `sigstore/cosign-installer` → v4.1.1.

---

## [v0.15.2] - 2026-03-26

### Changed
- Dependency update: `requests` → v2.33.0.

---

## [v0.15.1] - 2026-03-24

### Fixed
- Resolve semgrep CSRF, SSRF, and NaN-injection findings in the invite creation form.
- Swap `#page-style` on PJAX navigation to prevent CSS bleed between tabs.

---

## [v0.15.0] - 2026-03-23

### Added
- **Persistent PJAX outer shell** — `manual_ui.html` becomes the persistent outer shell; nav clicks swap only `#page-content` and `#page-style` without a full reload. Now Playing is included in the nav bar.
- Library scan trigger moved from the dashboard to the Now Playing page.

---

## [v0.14.2] - 2026-03-23

### Fixed
- Set map container height inline and call `map.invalidateSize()` after PJAX injection so Leaflet tiles render correctly.

---

## [v0.14.1] - 2026-03-23

### Fixed
- Pass `plex_url` to the `now_playing` template so thumbnail proxy URLs are constructed correctly.

---

## [v0.14.0] - 2026-03-23

### Added
- Now Playing page enhancements — larger map, display of both local and remote IP addresses, full library scan trigger, fix for remote session pause-state detection.

---

## [v0.13.9] - 2026-03-23

### Fixed
- Read `remotePublicAddress` from the raw Plex XML attribute rather than a parsed property, fixing blank geo maps for remote players.

---

## [v0.13.8] - 2026-03-23

### Fixed
- Merge quality values across deduplicated webhook events so multi-episode imports show all unique qualities.
- Prefer the remote public IP over the local IP when looking up geolocation for the Now Playing map.

---

## [v0.13.7] - 2026-03-23

### Security
- Replace `send_file` with `make_response` in the thumbnail proxy to eliminate the path-injection taint flow flagged by CodeQL.

---

## [v0.13.6] - 2026-03-23

### Security
- Whitelist allowed content-types in the thumbnail proxy to break the path-taint chain detected by static analysis.

---

## [v0.13.5] - 2026-03-23

### Security
- Serve thumbnail proxy responses via `send_file` to eliminate the XSS sink flagged by CodeQL.

---

## [v0.13.4] - 2026-03-23

### Security
- Validate image magic bytes in the thumbnail proxy before serving the response.

---

## [v0.13.3] - 2026-03-23

### Fixed
- Sanitize the thumbnail cache key to safe path characters only, preventing path traversal.
- Show all unique quality values when a multi-episode import contains files of different qualities.

---

## [v0.13.2] - 2026-03-23

### Fixed
- Catch curl errors in the Docker health check retry loop so transient failures do not abort the check.

### Changed
- Dependency updates: `actions/upload-artifact` → v7; `plexapi` → v4.18.1.

---

## [v0.13.1] - 2026-03-20

### Changed
- Minor internal CI adjustments (no user-facing changes).

---

## [v0.13.0] - 2026-03-20

### Added
- **Demo mode** (`DEMO_MODE=true`) — runs the app with synthetic data so the UI can be explored without a live Plex server.
- **Now Playing page** (`/now-playing`) — active Plex streams with player info, thumbnail, progress bar, stream quality, and an interactive Leaflet geo-map. Local-network IPs show a "Local Network" indicator.
- **Invite management** (`/invites`) — create time-limited Plex invite links; configure library sections, sync/channels permissions, home-user flag, max uses, and link/access expiry. Public acceptance flow at `/invite/<token>`.

### Fixed
- Restore full invite system that had been lost in a prior refactor.

---

## [v0.12.2] - 2026-03-20

### Changed
- Minor internal adjustments (no user-facing changes).

---

## [v0.12.1] - 2026-03-20

### Changed
- Minor internal adjustments (no user-facing changes).

---

## [v0.12.0] - 2026-03-20

### Added
- **Top pagination bar** — a second set of pagination controls above the sync history list so you can jump pages without scrolling to the bottom.
- **First / Last page buttons** and a **jump-to-page** number input alongside the standard Previous / Next controls.
- **Back-to-top button** — a fixed `↑ Top` button appears on the Sync tab after scrolling down; hidden on other tabs.
- **Clickable logo** — the header logo links back to the Sync tab home page.

---

## [v0.11.4] - 2026-03-19

### Fixed
- Episode hover tooltip width uses `max-content` so long filenames are never clipped.

---

## [v0.11.3] - 2026-03-19

### Fixed
- Widen episode hover tooltip and display one filename per line for easier reading.

---

## [v0.11.2] - 2026-03-19

### Fixed
- Widen tag legend box to 180 px to prevent text overflow on longer label text.

---

## [v0.11.1] - 2026-03-19

### Fixed
- Remove truncation ellipsis from the episode hover tooltip so every filename is fully visible.

---

## [v0.11.0] - 2026-03-26

### Added
- **PJAX single-page navigation** — clicking nav tabs (Sync, Now Playing, Invites) swaps only `#page-content` and `#page-style` without a full page reload, preserving scroll position and avoiding flash-of-unstyled-content between tabs.
- **Now Playing page** (`/now-playing`) — dedicated page showing all active Plex streams with player info, media thumbnail, progress bar, stream quality, and an interactive Leaflet map showing the player's approximate geolocation. Local-network IPs show a "Local Network" indicator instead of a map.
- **Full library scan from Now Playing UI** — a library selector on the Now Playing page lets you trigger a full Plex section scan directly from the UI without navigating away.
- **Invite management** (`/invites`) — create and manage time-limited Plex invite links; configure allowed library sections, sync/channels permissions, home-user flag, max uses, and link/access expiry. Invite acceptance flow at `/invite/<token>` walks the user through confirming their Plex username.

### Fixed
- **Tab-aware chrome** — the tag legend and back-to-top button are now shown only on the Sync tab. When navigating to a non-Sync tab they are hidden; when navigating back to Sync from a page that never had them in the DOM they are injected from the fetched HTML.
- **Auto-refresh preserved across tab switches** — PJAX navigation now properly cleans up and re-initialises page timers so the sync history countdown and Now Playing poll continue after switching tabs.

### Security
- **Information exposure through exception (CodeQL)** — two API endpoints (`/api/scan/library`, `/api/libraries`) previously returned raw `str(exc)` in JSON error responses, leaking internal Plex details. Errors are now logged server-side and a generic message is returned to the client.
- **NaN injection / boolean coercion (semgrep)** — invite creation form fields (`allow_sync`, `allow_channels`, `home_user`) now use `'field' in request.form` instead of `bool(request.form.get('field'))`, preventing a non-empty string like `"false"` from being coerced to `True`.
- **CSRF false positive suppression (semgrep)** — `invite_onboard.html` form action switched to `url_for()` and annotated with `nosemgrep: django-no-csrf-token`; Flask-WTF `CSRFProtect` is active globally and the token is present on the very next line.

### Changed
- Dependency update: `requests` → v2.33.0.
- CI: `sigstore/cosign-installer` action updated to v4.1.1.

---

## [v0.10.0] - 2026-03-18

### Added
- **Custom formats fetched from arr API** — custom formats are now retrieved directly from the Sonarr/Radarr `/episodefile/{id}` or `/moviefile/{id}` endpoint instead of relying on the webhook payload, which can be incomplete or stale.

### Fixed
- **Waitress WSGI server** — replaced the Flask development server with [waitress](https://docs.pylonsproject.org/projects/waitress/) for production use.
- **`EpisodeFileDelete` / `MovieFileDelete` skipping** — the event names in `_SKIP` were incorrect (`EpisodeFileDelete` instead of `EpisodeFileDeleted`); events are now skipped as intended.
- **Custom format tag tooltip** — hovering a custom format (purple) tag now shows a `"Format"` tooltip label, consistent with Quality and Profile tags.
- **Episode tooltip truncation** — filenames in the multi-episode hover tooltip no longer truncate with an ellipsis; they wrap fully so every filename is readable regardless of length.

### Changed
- Raw `quality` and `customFormats` fields from every incoming Sonarr/Radarr webhook are now logged at `INFO` level, making it easier to diagnose mismatches between what the arr sends and what gets stored.
- CI: `templates/**` added to the Docker workflow path filter so image builds are triggered when template files change.

### Security
- **Reflected XSS (CodeQL #2/#3)** — webhook responses no longer echo user-supplied data (`path`, `eventType`) back in the JSON body, eliminating the taint flows flagged by CodeQL.
- **Open redirect (login)** — the post-login `next` redirect is now replaced entirely with a static `redirect(url_for('manual_webhook'))`, removing all user-controlled data from the call to `redirect()`.
- **CSRF protection** — replaced the invalid Django-style `{% csrf_token %}` tag with proper Flask-WTF CSRF token injection (`{{ csrf_token() }}`) in both the login and manual UI forms.
- **SSTI prevention** — inline template strings moved to files under `templates/` and rendered via `render_template()`, eliminating server-side template injection risk.
- **SQL injection prevention** — removed f-string interpolation in raw SQL queries; all dynamic values now use parameterised query placeholders.
- **Pip CVE-2026-1703** — base Docker image pins `pip >= 26.0` to address the path traversal vulnerability.

---

## [v0.9.0] - 2026-03-14

### Added
- **Tag colour legend** — a fixed panel on the left side of the web UI lists the three tag colours and what they mean: green = Quality Profile, blue = Quality, purple = Custom Format. The legend is hidden automatically on narrow viewports where it would overlap the main content.

### Security
- **Open redirect hardening** — the post-login `next` redirect now additionally rejects URLs with an explicit scheme (e.g. `javascript:`, `data:`, `http:`) and protocol-relative URLs (e.g. `//evil.com`). Only strict relative paths beginning with `/` are accepted; everything else falls back to the default page.

---

## [v0.8.0] - 2026-03-07

### Added
- **Hoverable quality and profile tags** — hovering a quality or profile tag shows a small tooltip label (`"Quality"` / `"Profile"`) so the purpose of each tag is immediately clear without needing to know the colour convention.
- **Filterable quality and profile tags** — clicking any quality or profile tag filters the sync history to entries matching that exact value. The active tag is highlighted with a colour-matched glow ring. Active filters appear as dismissible `×` pills in the filter bar alongside the status pills. All active filters (search, status, quality, profile) are preserved across pagination and search-form submits.

### Fixed
- Tag tooltips now use a dark background (`#1a1a2e`) with light text for legibility against all tag colours.

---

## [v0.7.0] - 2026-03-07

### Added
- **Event type in webhook logs** — the `eventType` field from each Sonarr/Radarr webhook is included in the processing log line for easier debugging.

### Fixed
- Sonarr and Radarr API credentials are validated at startup and their configured/missing state is logged, so misconfigured quality-profile lookups are immediately visible.
- Removed a spurious double border line above the pagination buttons in the sync history UI.

---

## [v0.6.0] - 2026-03-07

### Added
- **Quality profile badges** — the quality profile name (e.g. `HD Quality`, `Any`) is fetched from the Sonarr/Radarr API using the profile ID from the webhook and displayed as a green tag alongside quality and custom-format tags. Profile ID→name mapping is cached in memory to avoid redundant API calls.

---

## [v0.5.0] - 2026-03-05

### Added
- **Auto-refresh with countdown** — the sync history panel refreshes automatically every 30 seconds. A live countdown timer shows seconds until the next refresh and a manual `↻` button triggers an immediate update.

---

## [v0.4.0] - 2026-03-05

### Added
- **Quality and custom-format tags** — each sync history entry now captures the file quality (e.g. `WEBDL-1080p`) and custom format names (e.g. `Uncensored`, `JA+EN Audio`) from the Sonarr/Radarr webhook payload and displays them as colour-coded inline tags beneath the episode info. Quality tags are shown in blue; custom-format tags in purple. Works for single downloads, batch/season-pack imports, rename events, and Radarr movies.

### Fixed
- Quality and custom-format values are now correctly extracted from the nested `quality.quality.name` and `customFormatScore` fields in Sonarr/Radarr webhook payloads.

### Changed
- Renovate updated `docker/setup-buildx-action` to v4 and `docker/login-action` to v4.

---

## [v0.3.0] - 2026-03-03

### Added
- All environment variables are logged at startup with secret values redacted, making misconfiguration easier to spot.
- Flask development-server startup banner is suppressed for cleaner container logs.

### Fixed
- Sonarr upgrade events (and standalone file-delete events) no longer record the **old** episode filename in sync history. `EpisodeFileDeleted`, `SeriesDelete`, `MovieFileDeleted`, `MovieDelete`, and `Grab` events are now silently skipped — the `Download` event that follows an upgrade is sufficient to trigger the scan with the correct new filename.
- Additional guard for Sonarr `Download` events with `isUpgrade: true`: if the `episodeFile` field transiently references one of the files listed in `deletedFiles` (the files being replaced), that stale filename is discarded rather than written to history.
- Multi-episode deduplication: when Sonarr fires both an `Import` and a trailing `Rename` webhook for the same episodes, the rename no longer creates a duplicate history entry with a doubled episode count.

### Changed
- Added Trivy container image vulnerability scanning to the Docker CI workflow.
- Added `workflow_dispatch` trigger to allow manual runs of the Docker publish workflow.

---

## [v0.2.0] - 2026-03-02

### Added
- **Stats API** — new unauthenticated `GET /api/stats` endpoint returning aggregate sync counts (total, ok, failed, sonarr, radarr, manual), average duration, queue depth, in-flight count, worker status, and last sync info. Designed for the [Homepage](https://gethomepage.dev) `customapi` widget; widget YAML snippet included in the endpoint docstring
- **Episode hover tooltip** — when multiple episodes are merged into a single sync record the episode-count badge (e.g. `5 episodes`) now shows a dropdown tooltip on hover listing every individual filename. Tooltip only appears when filenames are known (new-format records); old count-only records display the badge without a tooltip
- **History search bar** — text field above the sync history list that filters by path using a server-side SQL `LIKE` query so results span all pages, not just the currently visible page. Debounced auto-submit fires 400 ms after the user stops typing
- **History status filter** — **All / OK / Failed** pill buttons filter the history list by status. Active pill is highlighted in the matching colour (amber / green / red). Search text and status filter are preserved across pagination and when switching between filter tabs

### Changed
- Episode data for batch Sonarr imports is now stored as a JSON list of filenames (e.g. `["S01E01.mkv","S01E02.mkv"]`) instead of a plain count string. Enables the hover tooltip. Single-episode records continue to store a plain filename string. Old count-only records (`"N episodes"`) are handled transparently
- `_merge_episode_counts` updated to merge JSON filename lists and dedup by normalised SxxExx key; falls back to additive count for legacy records that carry no filenames

---

## [v0.1.2]

### Added
- `SYNC_COOLDOWN` documented in README env var table and `.env.example`

---

## [v0.1.1] - 2026-02-28

### Added
- Post-sync cooldown window (`SYNC_COOLDOWN`, default `5m`) — after a path finishes processing it is held in a cooldown set for the configured duration; any Sonarr follow-up events that arrive within that window (e.g. the `Rename` webhook that fires after a `Download`) are silently dropped, preventing duplicate history entries for the same show

### Fixed
- Multi-episode deduplication: when Sonarr fires 3+ rapid webhooks for separate episodes that all map to the same show folder, the dedup logic now merges the episode counts instead of silently discarding duplicates — the history record correctly shows e.g. `3 episodes` rather than only the first episode's filename
- Duplicate history entries caused by Sonarr's trailing `Rename` webhook arriving after a `Download` task had already finished processing

---

## [v0.1.0] - 2026-02-27

### Added
- Logo SVG displayed in the WebUI dashboard header and login card, replacing the plain text placeholder
- CSS `drop-shadow` glow applied to the logo icon for visual consistency with the accent colour
- `logo.svg` added to the repository and displayed in the README header

---

## [v0.0.16] - 2026-02-27

### Added
- Episode count badge rendered in the sync history UI for season pack / multi-episode imports, distinguishing them from single-file downloads at a glance
- SVG favicon embedded as an inline data-URI in both the dashboard and login templates — no external file dependency

---

## [v0.0.15] - 2026-02-27

### Changed
- Removed mergerfs options from Docker Compose example
- Updated README screenshots

---

## [v0.0.14] - 2026-02-26

### Added
- `RCLONE_PATH_REPLACEMENTS` — decouples the path sent to rclone VFS refresh from the Plex library path, supporting setups where the rclone remote host path differs from the container mount target

---

## [v0.0.13] - 2026-02-26

### Added
- Handle all three Sonarr episode payload variants: `episodeFile` (single download), `episodeFiles` (season pack / batch), and `renamedEpisodeFiles` (rename events)

---

## [v0.0.12] - 2026-02-25

### Fixed
- Sonarr webhooks now always scan the show root folder rather than the season subfolder, ensuring Plex correctly associates new episodes with the existing show entry

---

## [v0.0.11] - 2026-02-25

### Added
- Episode filename shown in the recent syncs history list for Sonarr events (single episode shows filename, batch shows count)

---

## [v0.0.10] - 2026-02-25

### Changed
- Web UI moved from `/webhook/manual` to the root path `/` — the dashboard is now accessible directly at the container URL
- Sonarr scan path changed to season subfolder (later corrected in [v0.0.12](#v0012---2026-02-25))

---

## [v0.0.9] - 2026-02-20

### Changed
- Upgraded Flask to 3.1.3

---

## [v0.0.7] - 2026-02-15

### Changed
- Upgraded base Docker image to Python 3.14 slim
- Fixed typos from rebrand

---

## [v0.0.6] - 2026-02-15

### Fixed
- Dockerfile typo

---

## [v0.0.5] - 2026-02-15

### Changed
- Project rebranded to **Media Servarr Sync**

---

## [v0.0.4] - 2026-02-15

### Fixed
- Removed stale path info from script output

---

## [v0.0.3] - 2026-02-15

### Fixed
- Dockerfile script name correction post-rebrand

---

## [v0.0.1] - 2026-02-15

### Added
- Initial project push with core webhook receiver for Sonarr and Radarr
- Plex library scan triggered on webhook receipt via PlexAPI
- Plex timeout handling with up to 3 retries and 10 s back-off; connection invalidated and re-established between attempts
- Metadata analysis (`item.analyze()`) after successful scan to update Plex match data
- Thread-safe task queue with a background worker daemon thread
- In-flight deduplication — prevents the same folder being queued more than once simultaneously
- SQLite-backed sync history with per-page pagination in the UI
- Sync history retention configurable via `HISTORY_DAYS` environment variable
- Optional rclone VFS cache integration (`USE_RCLONE`, `RCLONE_RC_URL`) to issue VFS forget + async refresh before scanning
- Configurable webhook delay (`WEBHOOK_DELAY`) to allow Sonarr time to finish writing before scanning
- Minimum file age check (`MINIMUM_AGE`) to ensure files have settled on disk before scanning
- Path replacement mappings for Plex paths, rclone paths, and library section IDs via environment variables
- Login / logout authentication protecting the manual trigger UI; credentials configured via `MANUAL_USER` and `MANUAL_PASS`
- Timezone-aware timestamps throughout the sync history UI
- `PLEXAPI_HEADER_IDENTIFIER` environment variable to override the Plex client identifier sent with API requests
- Proper health check endpoint (`/health`) returning JSON with Plex connectivity, rclone state, queue depth, and worker thread status; responds HTTP 207 when degraded
- GitHub Actions CI/CD workflows for Docker image publishing
- Docker Compose configuration with JSON log rotation (10 MB max, 3 files) and persistent data volume
- Docker health check hitting `/health` at 30 s intervals
- LICENSE file (MIT)
- Renovate bot configuration for automated dependency updates
