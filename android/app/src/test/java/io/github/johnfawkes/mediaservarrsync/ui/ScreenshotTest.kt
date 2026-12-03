package io.github.johnfawkes.mediaservarrsync.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.Scaffold
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.foundation.layout.padding
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.johnfawkes.mediaservarrsync.Fixtures
import io.github.johnfawkes.mediaservarrsync.TestApplication
import io.github.johnfawkes.mediaservarrsync.data.ApiJson
import io.github.johnfawkes.mediaservarrsync.data.Bandwidth
import io.github.johnfawkes.mediaservarrsync.data.HistoryPage
import io.github.johnfawkes.mediaservarrsync.data.InvitesResponse
import io.github.johnfawkes.mediaservarrsync.data.Library
import io.github.johnfawkes.mediaservarrsync.data.PlaySession
import io.github.johnfawkes.mediaservarrsync.data.Resources
import io.github.johnfawkes.mediaservarrsync.data.ServerStats
import io.github.johnfawkes.mediaservarrsync.data.ServerUrls
import io.github.johnfawkes.mediaservarrsync.data.SyncStats
import io.github.johnfawkes.mediaservarrsync.ui.history.HistoryContent
import io.github.johnfawkes.mediaservarrsync.ui.history.HistoryState
import io.github.johnfawkes.mediaservarrsync.ui.history.StatusFilter
import io.github.johnfawkes.mediaservarrsync.ui.invites.InviteDraft
import io.github.johnfawkes.mediaservarrsync.ui.invites.InvitesContent
import io.github.johnfawkes.mediaservarrsync.ui.invites.InvitesState
import io.github.johnfawkes.mediaservarrsync.ui.invites.NewInviteForm
import io.github.johnfawkes.mediaservarrsync.ui.login.LoginContent
import io.github.johnfawkes.mediaservarrsync.ui.login.LoginState
import io.github.johnfawkes.mediaservarrsync.ui.nowplaying.NowPlayingContent
import io.github.johnfawkes.mediaservarrsync.ui.nowplaying.NowPlayingState
import io.github.johnfawkes.mediaservarrsync.ui.scan.ScanContent
import io.github.johnfawkes.mediaservarrsync.ui.scan.ScanState
import io.github.johnfawkes.mediaservarrsync.ui.server.ServerContent
import io.github.johnfawkes.mediaservarrsync.ui.server.ServerState
import io.github.johnfawkes.mediaservarrsync.ui.settings.SettingsContent
import io.github.johnfawkes.mediaservarrsync.ui.settings.SettingsState
import io.github.johnfawkes.mediaservarrsync.update.AppUpdate
import io.github.johnfawkes.mediaservarrsync.update.UpdatePhase
import io.github.johnfawkes.mediaservarrsync.update.UpdateState
import io.github.johnfawkes.mediaservarrsync.ui.theme.Palette
import io.github.johnfawkes.mediaservarrsync.ui.theme.ServarrTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.OffsetDateTime
import kotlin.math.sin

/** Renders each screen with realistic data. `./gradlew recordRoborazziDebug` saves the PNGs. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = RobolectricDeviceQualifiers.Pixel7, application = TestApplication::class)
class ScreenshotTest {
    @get:Rule val compose = createComposeRule()

    private fun shot(name: String, content: @Composable () -> Unit) {
        compose.setContent { ServarrTheme { androidx.compose.material3.Surface(Modifier.fillMaxSize(), color = Palette.Bg, contentColor = Palette.Text) { content() } } }
        compose.onRoot().captureRoboImage("build/screenshots/$name.png")
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun Chrome(title: String, selected: Int, content: @Composable () -> Unit) {
        Scaffold(
            topBar = { TopAppBar(title = { Text(title) }) },
            bottomBar = {
                NavigationBar {
                    listOf("History" to Icons.Outlined.History, "Playing" to Icons.Outlined.PlayCircle,
                        "Server" to Icons.Outlined.Dns, "Scan" to Icons.Outlined.FolderOpen,
                        "Invites" to Icons.Outlined.PersonAdd).forEachIndexed { i, (l, ic) ->
                        NavigationBarItem(selected = i == selected, onClick = {}, icon = { Icon(ic, null) }, label = { Text(l, maxLines = 1) })
                    }
                }
            },
        ) { p -> Box(Modifier.padding(p)) { content() } }
    }

    // Real items from the server, with timestamps moved to "just now"-ish so the relative times read naturally.
    private val history = ApiJson.decodeFromString<HistoryPage>(Fixtures.read("history")).let { page ->
        val now = OffsetDateTime.now()
        page.copy(items = page.items.mapIndexed { i, it -> it.copy(ts = now.minusMinutes((i * 37 + 3).toLong()).toString()) })
    }

    @Test fun login_server() = shot("1_login_server") { LoginContent(LoginState(serverUrl = "http://192.168.1.10:5000")) }

    @Test fun login_credentials() = shot("2_login_credentials") {
        LoginContent(LoginState(connectedTo = ServerUrls.normalize("https://sync.example.com"), username = "admin", plexAvailable = true))
    }

    @Test fun login_plex_waiting() = shot("2b_login_plex_waiting") {
        LoginContent(LoginState(connectedTo = ServerUrls.normalize("https://sync.example.com"), plexAvailable = true, waitingForPlex = true))
    }

    @Test fun history_all() = shot("3_history") {
        Chrome("History", 0) { HistoryContent(HistoryState(items = history.items, total = history.total, page = 1, totalPages = 1, loading = false)) }
    }

    @Test fun history_failed() = shot("4_history_failed") {
        Chrome("History", 0) {
            HistoryContent(HistoryState(items = history.items.filter { it.failed }, filter = StatusFilter.FAILED,
                total = 2, page = 1, totalPages = 1, loading = false))
        }
    }

    @Test fun now_playing() = shot("5_now_playing") {
        Chrome("Now Playing", 1) {
            NowPlayingContent(NowPlayingState(loading = false, sessions = listOf(
                PlaySession("1", "episode", "Napkins", showTitle = "The Bear", seasonEpisode = "S03E01", progressPct = 42.0,
                    viewOffsetMs = 1_210_000, durationMs = 2_880_000, state = "playing", streamType = "Direct Play",
                    videoResolution = "1080", bitrateKbps = 8400, user = "anon", playerDevice = "Living Room TV", playerProduct = "Plex for Android (TV)"),
                PlaySession("2", "movie", "Dune: Part Two", year = 2024, progressPct = 71.0, viewOffsetMs = 7_100_000,
                    durationMs = 9_960_000, state = "paused", streamType = "HW Transcode", videoResolution = "4k",
                    bitrateKbps = 20000, user = "family", playerDevice = "iPhone", playerProduct = "Plex for iOS"),
            )))
        }
    }

    @Test fun server() = shot("6_server") {
        fun wave(base: Double, amp: Double, k: Double) = List(30) { (base + amp * sin(it / k)).toFloat() }
        Chrome("Server", 2) {
            ServerContent(ServerState(
                stats = ServerStats(Resources(31.0, 12.0, 58.0, 21.0), Bandwidth(840_000_000L / 8, 310_000_000L / 8, 0)),
                sync = ApiJson.decodeFromString<SyncStats>(Fixtures.read("stats")),
                cpuHost = wave(28.0, 9.0, 3.0), cpuPlex = wave(11.0, 5.0, 2.0),
                ramHost = wave(57.0, 3.0, 5.0), ramPlex = wave(21.0, 2.0, 4.0),
            ))
        }
    }

    @Test fun scan() = shot("7_scan") {
        Chrome("Scan", 3) {
            ScanContent(ScanState(path = "/data/tv/The Bear (2022)", libraries = listOf(
                Library("1", "TV Shows", "show"), Library("2", "Movies", "movie"), Library("3", "Music", "artist"))))
        }
    }

    private val appUpdate = AppUpdate("0.32.0", "https://github.com/JohnFawkes/Media-Servarr-Sync/releases/download/v0.32.0/media-servarr-sync-v0.32.0.apk",
        "media-servarr-sync-v0.32.0.apk", 2_236_382, "https://github.com/JohnFawkes/Media-Servarr-Sync/releases/tag/v0.32.0")

    @Test fun settings() = shot("8_settings") {
        SettingsContent(SettingsState(serverUrl = "https://sync.example.com/", alertsEnabled = true, appVersion = "0.31.1"),
            update = UpdateState("0.31.1", phase = UpdatePhase.Available(appUpdate)))
    }

    @Test fun settings_downloading() = shot("8b_settings_downloading") {
        SettingsContent(SettingsState(serverUrl = "https://sync.example.com/", alertsEnabled = true, appVersion = "0.31.1"),
            update = UpdateState("0.31.1", phase = UpdatePhase.Downloading(appUpdate, 62)))
    }

    // Real invites from the server, with dates moved relative to now so they read naturally.
    private val invites = ApiJson.decodeFromString<InvitesResponse>(Fixtures.read("invites")).let { r ->
        val now = OffsetDateTime.now()
        r.copy(invites = r.invites.mapIndexed { i, inv ->
            inv.copy(
                linkExpiresAt = inv.linkExpiresAt?.let { (if (inv.state == "expired") now.minusDays(6) else now.plusDays(6L - i)).toString() },
                grants = inv.grants.mapIndexed { j, g ->
                    g.copy(acceptedAt = now.minusHours((i * 20 + j * 7 + 2).toLong()).toString(),
                        accessExpiresAt = g.accessExpiresAt?.let { now.plusDays(29).toString() })
                },
            )
        })
    }

    @Test fun invites() = shot("9_invites") {
        Chrome("Invites", 4) { InvitesContent(InvitesState(loading = false, invites = invites.invites, publicUrl = invites.publicUrl)) }
    }

    @Test fun new_invite() = shot("10_new_invite") {
        NewInviteForm(
            draft = InviteDraft(label = "Alex", sectionIds = setOf("1", "2"), durationDays = 90, linkExpiresDays = 14),
            libraries = listOf(Library("1", "TV Shows", "show"), Library("2", "Movies", "movie"), Library("3", "Music", "artist")),
            librariesError = null, creating = false, onChange = {}, onCreate = {}, onCancel = {},
        )
    }
}
