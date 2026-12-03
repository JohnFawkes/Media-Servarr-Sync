package io.github.johnfawkes.mediaservarrsync.ui.invites

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import io.github.johnfawkes.mediaservarrsync.data.CreateInviteRequest
import io.github.johnfawkes.mediaservarrsync.data.CreateInviteResponse
import io.github.johnfawkes.mediaservarrsync.data.Invite
import io.github.johnfawkes.mediaservarrsync.data.InviteGrant
import io.github.johnfawkes.mediaservarrsync.data.InvitesResponse
import io.github.johnfawkes.mediaservarrsync.data.LibrariesResponse
import io.github.johnfawkes.mediaservarrsync.data.Library
import io.github.johnfawkes.mediaservarrsync.data.RevokeResponse
import io.github.johnfawkes.mediaservarrsync.ui.Format
import io.github.johnfawkes.mediaservarrsync.ui.components.ErrorRow
import io.github.johnfawkes.mediaservarrsync.ui.components.MessageState
import io.github.johnfawkes.mediaservarrsync.ui.components.Tag
import io.github.johnfawkes.mediaservarrsync.ui.login.isPrivateHost
import io.github.johnfawkes.mediaservarrsync.ui.theme.Mono
import io.github.johnfawkes.mediaservarrsync.ui.theme.Palette
import io.github.johnfawkes.mediaservarrsync.ui.theme.accentOutlinedColors
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

interface InviteSource {
    suspend fun invites(): ApiResult<InvitesResponse>
    suspend fun libraries(): ApiResult<LibrariesResponse>
    suspend fun create(request: CreateInviteRequest): ApiResult<CreateInviteResponse>
    suspend fun revokeInvite(token: String): ApiResult<RevokeResponse>
    suspend fun revokeGrant(id: Long): ApiResult<RevokeResponse>
}

/** The web form's choices, in days. */
val AccessChoices = listOf(0 to "Permanent", 30 to "30 days", 60 to "60 days", 90 to "90 days", 180 to "6 months", 365 to "1 year")
val LinkChoices = listOf(7 to "7 days", 14 to "14 days", 30 to "30 days", 0 to "Never")

/** The new-invite form, with the web form's defaults. */
data class InviteDraft(
    val label: String = "",
    val sectionIds: Set<String> = emptySet(),
    val allowSync: Boolean = false,
    val allowChannels: Boolean = true,
    val homeUser: Boolean = false,
    val durationDays: Int = 0,
    val linkExpiresDays: Int = 7,
    val maxUses: String = "1",
) {
    val maxUsesValue: Int? get() = maxUses.trim().toIntOrNull()?.takeIf { it in 0..1000 }

    fun toRequest(): CreateInviteRequest? = maxUsesValue?.let {
        CreateInviteRequest(
            label = label.trim(),
            sectionIds = sectionIds.sortedBy { id -> id.toIntOrNull() ?: Int.MAX_VALUE },
            allowSync = allowSync, allowChannels = allowChannels, homeUser = homeUser,
            durationDays = durationDays, maxUses = it, linkExpiresDays = linkExpiresDays,
        )
    }
}

data class InvitesState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val invites: List<Invite> = emptyList(),
    val publicUrl: String? = null,
    val error: String? = null,
    val libraries: List<Library> = emptyList(),
    val librariesError: String? = null,
    /** Non-null while the new-invite form is open. */
    val draft: InviteDraft? = null,
    val creating: Boolean = false,
    /** The invite just made, shown with Share and Copy until dismissed. */
    val created: Invite? = null,
    /** Revokes in flight: "i:<token>" and "g:<grant id>". */
    val busy: Set<String> = emptySet(),
) {
    /** No public address is set and links point at a LAN or VPN address, so
     *  someone outside the network can't open them. */
    val linksArePrivate: Boolean
        get() = publicUrl == null &&
            (created ?: invites.firstOrNull())?.url?.toHttpUrlOrNull()?.host?.let(::isPrivateHost) == true
}

class InvitesViewModel(private val source: InviteSource) : ViewModel() {
    private val _state = MutableStateFlow(InvitesState())
    val state: StateFlow<InvitesState> = _state.asStateFlow()
    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    init { viewModelScope.launch { load() } }

    fun refresh() {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            load()
            _state.update { it.copy(refreshing = false) }
        }
    }

    private suspend fun load() {
        when (val r = source.invites()) {
            is ApiResult.Ok -> _state.update {
                it.copy(loading = false, invites = r.value.invites, publicUrl = r.value.publicUrl, error = null)
            }
            is ApiResult.Err -> _state.update { it.copy(loading = false, error = r.message) }
        }
    }

    fun newInvite() {
        _state.update { it.copy(draft = InviteDraft()) }
        if (_state.value.libraries.isEmpty()) viewModelScope.launch {
            when (val r = source.libraries()) {
                is ApiResult.Ok -> _state.update { it.copy(libraries = r.value.libraries, librariesError = null) }
                is ApiResult.Err -> _state.update { it.copy(librariesError = r.message) }
            }
        }
    }

    fun editDraft(change: (InviteDraft) -> InviteDraft) =
        _state.update { s -> s.draft?.let { s.copy(draft = change(it)) } ?: s }

    fun cancelDraft() = _state.update { it.copy(draft = null) }

    fun create() {
        val s = _state.value
        val request = s.draft?.toRequest() ?: return   // the form already says what's wrong
        if (s.creating) return
        _state.update { it.copy(creating = true) }
        viewModelScope.launch {
            when (val r = source.create(request)) {
                is ApiResult.Ok -> {
                    val made = r.value.invite
                    _state.update {
                        it.copy(creating = false, draft = null, created = made,
                            invites = listOf(made) + it.invites.filter { i -> i.id != made.id })
                    }
                }
                is ApiResult.Err -> {
                    _state.update { it.copy(creating = false) }
                    _messages.send(r.message)
                }
            }
        }
    }

    fun dismissCreated() = _state.update { it.copy(created = null) }

    fun revokeInvite(invite: Invite) =
        act("i:${invite.token}", { source.revokeInvite(invite.token) }, "Invite link revoked")

    fun revokeGrant(grant: InviteGrant) =
        act("g:${grant.id}", { source.revokeGrant(grant.id) }, "Removed ${grant.plexUsername}")

    private fun act(key: String, call: suspend () -> ApiResult<RevokeResponse>, done: String) {
        if (key in _state.value.busy) return
        _state.update { it.copy(busy = it.busy + key) }
        viewModelScope.launch {
            val r = call()
            if (r is ApiResult.Ok) load()
            _state.update { it.copy(busy = it.busy - key) }
            _messages.send(when (r) { is ApiResult.Ok -> r.value.warning ?: done; is ApiResult.Err -> r.message })
        }
    }
}

/** The Invites tab with its dialogs. */
@Composable
fun InvitesScreen(
    state: InvitesState,
    onRefresh: () -> Unit,
    onNew: () -> Unit,
    onDraft: ((InviteDraft) -> InviteDraft) -> Unit,
    onCreate: () -> Unit,
    onCancelDraft: () -> Unit,
    onDismissCreated: () -> Unit,
    onShare: (Invite) -> Unit,
    onCopy: (Invite) -> Unit,
    onRevokeInvite: (Invite) -> Unit,
    onRevokeGrant: (InviteGrant) -> Unit,
) {
    InvitesContent(state, onRefresh, onNew, onShare, onCopy, onRevokeInvite, onRevokeGrant)
    state.draft?.let { draft ->
        Dialog(onDismissRequest = onCancelDraft, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize(), color = Palette.Bg, contentColor = Palette.Text) {
                NewInviteForm(draft, state.libraries, state.librariesError, state.creating, onDraft, onCreate, onCancelDraft)
            }
        }
    }
    state.created?.let { CreatedDialog(it, state.linksArePrivate, onShare, onCopy, onDismissCreated) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvitesContent(
    state: InvitesState,
    onRefresh: () -> Unit = {},
    onNew: () -> Unit = {},
    onShare: (Invite) -> Unit = {},
    onCopy: (Invite) -> Unit = {},
    onRevokeInvite: (Invite) -> Unit = {},
    onRevokeGrant: (InviteGrant) -> Unit = {},
) {
    var confirmInvite by remember { mutableStateOf<Invite?>(null) }
    var confirmGrant by remember { mutableStateOf<InviteGrant?>(null) }
    Box(Modifier.fillMaxSize()) {
        PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            when {
                state.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                state.error != null && state.invites.isEmpty() ->
                    MessageState("Couldn't load invites", state.error, action = "Try again", onAction = onRefresh)
                state.invites.isEmpty() -> MessageState(
                    title = "No invites yet",
                    body = "Create one to send someone a link that adds them to your Plex server.",
                    icon = Icons.Outlined.PersonAdd, action = "New invite", onAction = onNew,
                )
                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    state.error?.let { item { ErrorRow(it) } }
                    if (state.linksArePrivate) item { PrivateLinkNote() }
                    items(state.invites, key = { it.id }) { inv ->
                        InviteCard(inv, state.busy, onShare, onCopy, onRevoke = { confirmInvite = inv }, onRemove = { confirmGrant = it })
                    }
                }
            }
        }
        if (!state.loading && state.invites.isNotEmpty()) {
            ExtendedFloatingActionButton(
                onClick = onNew,
                icon = { Icon(Icons.Outlined.PersonAdd, null) },
                text = { Text("New invite") },
                containerColor = Palette.Accent, contentColor = Palette.Bg,
                modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            )
        }
    }
    confirmInvite?.let { inv ->
        AlertDialog(
            onDismissRequest = { confirmInvite = null },
            title = { Text("Revoke this invite?") },
            text = { Text("The link stops working. Anyone who already joined keeps their access until you remove them.") },
            confirmButton = { TextButton(onClick = { confirmInvite = null; onRevokeInvite(inv) }) { Text("Revoke", color = Palette.Error) } },
            dismissButton = { TextButton(onClick = { confirmInvite = null }) { Text("Cancel") } },
        )
    }
    confirmGrant?.let { g ->
        AlertDialog(
            onDismissRequest = { confirmGrant = null },
            title = { Text("Remove ${g.plexUsername}?") },
            text = { Text("They lose access to your Plex server straight away.") },
            confirmButton = { TextButton(onClick = { confirmGrant = null; onRevokeGrant(g) }) { Text("Remove", color = Palette.Error) } },
            dismissButton = { TextButton(onClick = { confirmGrant = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun PrivateLinkNote() {
    Text(
        "These links use this server's local address, so people outside your network can't open them. " +
            "On the dashboard, set Settings → Onboarding Links → Public URL to the address they can reach.",
        color = Palette.Warn,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier
            .fillMaxWidth()
            .background(Palette.Warn.copy(alpha = 0.08f), RoundedCornerShape(6.dp))
            .border(1.dp, Palette.Warn.copy(alpha = 0.3f), RoundedCornerShape(6.dp))
            .padding(12.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InviteCard(
    inv: Invite,
    busy: Set<String>,
    onShare: (Invite) -> Unit,
    onCopy: (Invite) -> Unit,
    onRevoke: () -> Unit,
    onRemove: (InviteGrant) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = Palette.Surface, contentColor = Palette.Text,
        shape = RoundedCornerShape(8.dp), border = BorderStroke(1.dp, Palette.Border),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    inv.label.ifBlank { "Unlabeled invite" },
                    style = MaterialTheme.typography.titleMedium,
                    color = if (inv.label.isBlank()) Palette.Muted else Palette.Text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                StateTag(inv.state)
            }
            Text("${usesText(inv)} · ${linkText(inv)}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            if (inv.isActive) {
                Text(inv.url, fontFamily = Mono, color = Palette.Info, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onShare(inv) }, colors = accentOutlinedColors()) {
                        Icon(Icons.Outlined.Share, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Share")
                    }
                    OutlinedButton(onClick = { onCopy(inv) }) {
                        Icon(Icons.Outlined.ContentCopy, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Copy")
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onRevoke, enabled = "i:${inv.token}" !in busy) { Text("Revoke", color = Palette.Error) }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (inv.sectionNames.isEmpty()) Tag("All libraries", Palette.Muted) else inv.sectionNames.forEach { Tag(it, Palette.Info) }
                Tag(accessText(inv.durationDays), Palette.Profile)
                if (inv.allowSync) Tag("Downloads", Palette.Format)
                if (inv.allowChannels) Tag("Live TV", Palette.Format)
                if (inv.homeUser) Tag("Plex Home", Palette.Format)
            }
            if (inv.grants.isNotEmpty()) {
                HorizontalDivider(color = Palette.Border)
                Text("JOINED", style = MaterialTheme.typography.labelSmall, color = Palette.Muted)
                inv.grants.forEach { g -> GrantRow(g, busy = "g:${g.id}" in busy, onRemove = { onRemove(g) }) }
            }
        }
    }
}

@Composable
private fun GrantRow(g: InviteGrant, busy: Boolean, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(g.plexUsername, style = MaterialTheme.typography.bodyMedium, color = if (g.revoked) Palette.Muted else Palette.Text)
            val detail = buildList {
                g.acceptedAt?.let { add("joined ${Format.relative(it)}") }
                when {
                    g.revoked -> add("access removed")
                    g.accessExpiresAt != null -> add("access until ${Format.day(g.accessExpiresAt)}")
                }
            }.joinToString(" · ").replaceFirstChar { it.uppercase() }
            if (detail.isNotEmpty()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = if (g.revoked) Palette.Error else Palette.Muted)
            }
        }
        if (!g.revoked) TextButton(onClick = onRemove, enabled = !busy) { Text("Remove", color = Palette.Error) }
    }
}

@Composable
private fun StateTag(state: String) = when (state) {
    "active" -> Tag("Active", Palette.Success)
    "revoked" -> Tag("Revoked", Palette.Error)
    "expired" -> Tag("Link expired", Palette.Muted)
    else -> Tag("Used up", Palette.Warn)
}

private fun usesText(inv: Invite) =
    if (inv.maxUses == 0) "${inv.uses} used, no limit" else "${inv.uses} of ${inv.maxUses} used"

private fun linkText(inv: Invite) = when {
    inv.state == "revoked" -> "link revoked"
    inv.linkExpiresAt == null -> "link never expires"
    inv.state == "expired" -> "link expired ${Format.day(inv.linkExpiresAt)}"
    else -> "link expires ${Format.day(inv.linkExpiresAt)}"
}

private fun accessText(days: Int) =
    if (days == 0) "Permanent access" else "Access: ${AccessChoices.firstOrNull { it.first == days }?.second ?: "$days days"}"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun NewInviteForm(
    draft: InviteDraft,
    libraries: List<Library>,
    librariesError: String?,
    creating: Boolean,
    onChange: ((InviteDraft) -> InviteDraft) -> Unit,
    onCreate: () -> Unit,
    onCancel: () -> Unit,
) {
    Scaffold(
        containerColor = Palette.Bg,
        topBar = {
            TopAppBar(
                title = { Text("New invite") },
                navigationIcon = { IconButton(onClick = onCancel) { Icon(Icons.Outlined.Close, "Close") } },
                actions = {
                    if (creating) CircularProgressIndicator(Modifier.padding(end = 16.dp).size(20.dp), strokeWidth = 2.dp)
                    else TextButton(onClick = onCreate, enabled = draft.maxUsesValue != null) { Text("Create") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            OutlinedTextField(
                value = draft.label,
                onValueChange = { v -> onChange { it.copy(label = v.take(100)) } },
                label = { Text("Who's it for?") },
                supportingText = { Text("Only you see this") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            FormSection("Libraries") {
                Text(
                    if (draft.sectionIds.isEmpty()) "Leave them all unticked to share every library"
                    else "${draft.sectionIds.size} of ${libraries.size} shared",
                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall,
                )
                librariesError?.let { ErrorRow("Couldn't load your libraries ($it). The invite will share every library.") }
                libraries.forEach { lib ->
                    val on = lib.id in draft.sectionIds
                    val toggle = { onChange { d -> d.copy(sectionIds = if (lib.id in d.sectionIds) d.sectionIds - lib.id else d.sectionIds + lib.id) } }
                    Row(Modifier.fillMaxWidth().clickable { toggle() }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = on, onCheckedChange = { toggle() })
                        Text(lib.title, modifier = Modifier.weight(1f))
                        libraryKind(lib.type)?.let { Text(it, color = Palette.Muted, style = MaterialTheme.typography.labelSmall) }
                    }
                }
            }
            FormSection("Permissions") {
                SwitchRow("Allow downloads", "Save media for offline viewing", draft.allowSync) { v -> onChange { it.copy(allowSync = v) } }
                SwitchRow("Live TV & channels", "Live TV, DVR and Plex channels", draft.allowChannels) { v -> onChange { it.copy(allowChannels = v) } }
                SwitchRow("Add to Plex Home", "A managed account; needs Plex Pass", draft.homeUser) { v -> onChange { it.copy(homeUser = v) } }
            }
            FormSection("Access after joining") {
                Choices(AccessChoices, draft.durationDays) { v -> onChange { it.copy(durationDays = v) } }
            }
            FormSection("Link expires after") {
                Choices(LinkChoices, draft.linkExpiresDays) { v -> onChange { it.copy(linkExpiresDays = v) } }
            }
            OutlinedTextField(
                value = draft.maxUses,
                onValueChange = { v -> onChange { it.copy(maxUses = v.filter(Char::isDigit).take(4)) } },
                label = { Text("How many people can use it") },
                supportingText = { Text(if (draft.maxUsesValue == null) "Enter a number from 0 to 1000" else "0 means no limit") },
                isError = draft.maxUsesValue == null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(8.dp))
        }
    }
}

/** Plex's section types in words. */
private fun libraryKind(type: String) = when (type) {
    "show" -> "TV"
    "movie" -> "Films"
    "artist" -> "Music"
    "photo" -> "Photos"
    else -> type.ifBlank { null }
}

@Composable
private fun FormSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = Palette.Accent)
        content()
    }
}

@Composable
private fun SwitchRow(title: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(hint, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Choices(options: List<Pair<Int, String>>, selected: Int, onSelect: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) ->
            FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(label) })
        }
    }
}

@Composable
fun CreatedDialog(inv: Invite, linksArePrivate: Boolean, onShare: (Invite) -> Unit, onCopy: (Invite) -> Unit, onDone: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Invite ready") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Send this link to ${inv.label.ifBlank { "the person you're inviting" }}. ${usesText(inv).replaceFirstChar { it.uppercase() }}, ${linkText(inv)}.")
                SelectionContainer { Text(inv.url, fontFamily = Mono, color = Palette.Info, style = MaterialTheme.typography.bodySmall) }
                if (linksArePrivate) PrivateLinkNote()
            }
        },
        confirmButton = { TextButton(onClick = { onShare(inv) }) { Text("Share") } },
        dismissButton = {
            Row {
                TextButton(onClick = { onCopy(inv) }) { Text("Copy") }
                TextButton(onClick = onDone) { Text("Done") }
            }
        },
    )
}
