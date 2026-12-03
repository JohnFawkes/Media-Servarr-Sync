package io.github.johnfawkes.mediaservarrsync.ui

import android.Manifest
import android.content.ClipData
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import io.github.johnfawkes.mediaservarrsync.AppContainer
import io.github.johnfawkes.mediaservarrsync.BuildConfig
import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import io.github.johnfawkes.mediaservarrsync.data.HistoryPage
import io.github.johnfawkes.mediaservarrsync.data.MessageResponse
import io.github.johnfawkes.mediaservarrsync.data.Session
import io.github.johnfawkes.mediaservarrsync.ui.history.HistoryContent
import io.github.johnfawkes.mediaservarrsync.ui.history.HistorySource
import io.github.johnfawkes.mediaservarrsync.ui.history.HistoryViewModel
import io.github.johnfawkes.mediaservarrsync.ui.history.StatusFilter
import io.github.johnfawkes.mediaservarrsync.ui.login.LoginScreen
import io.github.johnfawkes.mediaservarrsync.ui.login.LoginViewModel
import io.github.johnfawkes.mediaservarrsync.ui.nowplaying.NowPlayingContent
import io.github.johnfawkes.mediaservarrsync.ui.nowplaying.NowPlayingViewModel
import io.github.johnfawkes.mediaservarrsync.data.CreateInviteRequest
import io.github.johnfawkes.mediaservarrsync.ui.invites.InviteSource
import io.github.johnfawkes.mediaservarrsync.ui.invites.InvitesScreen
import io.github.johnfawkes.mediaservarrsync.ui.invites.InvitesViewModel
import io.github.johnfawkes.mediaservarrsync.ui.scan.ScanContent
import io.github.johnfawkes.mediaservarrsync.ui.scan.ScanViewModel
import io.github.johnfawkes.mediaservarrsync.ui.server.ServerContent
import io.github.johnfawkes.mediaservarrsync.ui.server.ServerViewModel
import io.github.johnfawkes.mediaservarrsync.ui.settings.SettingsContent
import io.github.johnfawkes.mediaservarrsync.ui.settings.SettingsState
import io.github.johnfawkes.mediaservarrsync.ui.settings.UpdateActions
import io.github.johnfawkes.mediaservarrsync.update.InstalledApp
import io.github.johnfawkes.mediaservarrsync.update.SystemApkDownloads
import io.github.johnfawkes.mediaservarrsync.update.UpdateChannel
import io.github.johnfawkes.mediaservarrsync.update.UpdateChecker
import io.github.johnfawkes.mediaservarrsync.update.UpdateViewModel
import io.github.johnfawkes.mediaservarrsync.work.Alerts
import kotlinx.coroutines.launch

/** Signed-in state as the UI sees it: unknown until the store has loaded. */
sealed interface Auth {
    data object Loading : Auth
    data object SignedOut : Auth
    data class SignedIn(val session: Session) : Auth
}

/** [short] is the bottom-bar label: five tabs leave no room for "Now Playing". */
private enum class Tab(val route: String, val label: String, val icon: ImageVector, val short: String = label) {
    History("history", "History", Icons.Outlined.History),
    NowPlaying("now", "Now Playing", Icons.Outlined.PlayCircle, short = "Playing"),
    Server("server", "Server", Icons.Outlined.Dns),
    Scan("scan", "Scan", Icons.Outlined.FolderOpen),
    Invites("invites", "Invites", Icons.Outlined.PersonAdd),
}

@Composable
fun ServarrApp(container: AppContainer, auth: Auth, openFailed: Boolean, onOpenFailedHandled: () -> Unit) {
    when (auth) {
        Auth.Loading -> Box(Modifier.fillMaxSize())
        Auth.SignedOut -> {
            val last by container.sessions.lastServerUrl.collectAsStateWithLifecycle("")
            val vm = viewModel(key = "login") { LoginViewModel(container.repository, initialServer = last) }
            LaunchedEffect(last) { if (vm.state.value.serverUrl.isBlank() && last.isNotBlank()) vm.onServerUrl(last) }
            LoginScreen(vm)
        }
        is Auth.SignedIn -> SignedInApp(container, auth.session, openFailed, onOpenFailedHandled)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SignedInApp(container: AppContainer, session: Session, openFailed: Boolean, onOpenFailedHandled: () -> Unit) {
    val repo = container.repository
    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route ?: Tab.History.route

    // One view model per tab, scoped to the signed-in session.
    val history = viewModel(key = "history-${session.serverUrl}") {
        HistoryViewModel(object : HistorySource {
            override suspend fun history(page: Int, status: String?, query: String?): ApiResult<HistoryPage> = repo.history(page, status, query)
            override suspend fun retry(id: Long): ApiResult<MessageResponse> = repo.retry(id)
        })
    }
    val nowPlaying = viewModel(key = "now-${session.serverUrl}") { NowPlayingViewModel(repo::sessions) }
    val server = viewModel(key = "server-${session.serverUrl}") { ServerViewModel(repo::serverStats, repo::syncStats) }
    val scan = viewModel(key = "scan-${session.serverUrl}") { ScanViewModel(repo::scanPath, repo::libraries, repo::scanLibrary) }
    val invites = viewModel(key = "invites-${session.serverUrl}") {
        InvitesViewModel(object : InviteSource {
            override suspend fun invites() = repo.invites()
            override suspend fun libraries() = repo.libraries()
            override suspend fun create(request: CreateInviteRequest) = repo.createInvite(request)
            override suspend fun revokeInvite(token: String) = repo.revokeInvite(token)
            override suspend fun revokeGrant(id: Long) = repo.revokeGrant(id)
        })
    }
    val updates = viewModel(key = "updates") {
        val installed = InstalledApp(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong(), UpdateChannel.forBuildType(BuildConfig.BUILD_TYPE))
        UpdateViewModel(installed, UpdateChecker(installed)::check, SystemApkDownloads(context.applicationContext))
    }
    val clipboard = LocalClipboard.current

    LaunchedEffect(history) { history.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(scan) { scan.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(invites) { invites.messages.collect { snackbar.showSnackbar(it) } }
    LaunchedEffect(openFailed) {
        if (openFailed) {
            history.setFilter(StatusFilter.FAILED)
            nav.navigate(Tab.History.route) { popUpTo(nav.graph.findStartDestination().id); launchSingleTop = true }
            onOpenFailedHandled()
        }
    }

    // Ask once for notification permission so failure alerts can appear.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !Alerts.canPost(context)) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(Tab.entries.firstOrNull { it.route == route }?.label ?: "Settings") },
                navigationIcon = {
                    if (route == "settings") IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back")
                    }
                },
                actions = {
                    if (route != "settings") IconButton(onClick = { nav.navigate("settings") { launchSingleTop = true } }) {
                        Icon(Icons.Outlined.Settings, "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(),
            )
        },
        bottomBar = {
            if (route != "settings") NavigationBar {
                Tab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = route == tab.route,
                        onClick = {
                            nav.navigate(tab.route) {
                                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(tab.icon, null) },
                        label = { Text(tab.short, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        NavHost(nav, startDestination = Tab.History.route, modifier = Modifier.padding(padding)) {
            composable(Tab.History.route) {
                val s by history.state.collectAsStateWithLifecycle()
                PollWhileVisible(history, 15_000) { history.silentRefresh() }
                HistoryContent(s, history::setFilter, history::setQuery, history::refresh, history::loadMore, history::retry)
            }
            composable(Tab.NowPlaying.route) {
                val s by nowPlaying.state.collectAsStateWithLifecycle()
                PollWhileVisible(nowPlaying, 10_000) { nowPlaying.refresh() }
                NowPlayingContent(s) { key -> repo.thumbUrl(key, 160, 240) }
            }
            composable(Tab.Server.route) {
                val s by server.state.collectAsStateWithLifecycle()
                PollWhileVisible(server, 5_000) { server.refresh() }
                ServerContent(s, onRefresh = server::pullRefresh)
            }
            composable(Tab.Scan.route) {
                val s by scan.state.collectAsStateWithLifecycle()
                ScanContent(s, scan::onPath, scan::queuePath, scan::scan)
            }
            composable(Tab.Invites.route) {
                val s by invites.state.collectAsStateWithLifecycle()
                InvitesScreen(
                    state = s,
                    onRefresh = invites::refresh,
                    onNew = invites::newInvite,
                    onDraft = invites::editDraft,
                    onCreate = invites::create,
                    onCancelDraft = invites::cancelDraft,
                    onDismissCreated = invites::dismissCreated,
                    onShare = { inv ->
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(Intent.EXTRA_SUBJECT, "Plex invite")
                            .putExtra(Intent.EXTRA_TEXT, inv.url)
                        context.startActivity(Intent.createChooser(send, "Share invite"))
                    },
                    onCopy = { inv ->
                        scope.launch {
                            clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Invite link", inv.url)))
                            // Android 13+ confirms a copy itself.
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) snackbar.showSnackbar("Link copied")
                        }
                    },
                    onRevokeInvite = invites::revokeInvite,
                    onRevokeGrant = invites::revokeGrant,
                )
            }
            composable("settings") {
                val alerts by container.sessions.alerts.collectAsStateWithLifecycle(null)
                val update by updates.state.collectAsStateWithLifecycle()
                val notifPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
                SettingsContent(
                    state = SettingsState(
                        serverUrl = session.serverUrl,
                        alertsEnabled = alerts?.enabled ?: true,
                        notificationsBlocked = !Alerts.canPost(context),
                        appVersion = BuildConfig.VERSION_NAME,
                    ),
                    onAlerts = { on -> scope.launch { container.sessions.setAlertsEnabled(on) } },
                    onAllowNotifications = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    },
                    onOpenDashboard = {
                        context.startActivity(Intent(Intent.ACTION_VIEW, session.serverUrl.toUri()))
                    },
                    onSignOut = { scope.launch { repo.signOut() } },
                    update = update,
                    updateActions = UpdateActions(
                        onCheck = updates::check,
                        onDownload = updates::download,
                        onCancel = updates::cancel,
                        onInstall = updates::install,
                        onOpenLink = { url -> context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) },
                    ),
                )
            }
        }
    }
}
