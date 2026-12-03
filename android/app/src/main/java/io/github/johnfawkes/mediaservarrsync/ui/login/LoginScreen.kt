package io.github.johnfawkes.mediaservarrsync.ui.login

import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.johnfawkes.mediaservarrsync.ui.components.ErrorRow
import io.github.johnfawkes.mediaservarrsync.ui.theme.Mono
import io.github.johnfawkes.mediaservarrsync.ui.theme.Palette
import io.github.johnfawkes.mediaservarrsync.ui.theme.accentOutlinedColors

@Composable
fun LoginScreen(vm: LoginViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(vm) {
        vm.openUrl.collect { url -> CustomTabsIntent.Builder().build().launchUrl(context, url.toUri()) }
    }
    // Back from the Plex tab: finish signing in now rather than at the next poll.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onResume() }
    LoginContent(
        state = state,
        onServerUrl = vm::onServerUrl, onUsername = vm::onUsername, onPassword = vm::onPassword,
        onConnect = vm::connect, onSignIn = vm::signIn, onPlex = vm::signInWithPlex,
        onCancelPlex = vm::cancelPlex, onReopenPlex = vm::reopenPlex, onChangeServer = vm::changeServer,
    )
}

@Composable
fun LoginContent(
    state: LoginState,
    onServerUrl: (String) -> Unit = {},
    onUsername: (String) -> Unit = {},
    onPassword: (String) -> Unit = {},
    onConnect: () -> Unit = {},
    onSignIn: () -> Unit = {},
    onPlex: () -> Unit = {},
    onCancelPlex: () -> Unit = {},
    onReopenPlex: () -> Unit = {},
    onChangeServer: () -> Unit = {},
) {
    Column(
        Modifier.fillMaxSize().systemBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(32.dp))
        Icon(Icons.Outlined.Sync, null, tint = Palette.Accent, modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(12.dp))
        Text("Servarr Sync", style = MaterialTheme.typography.headlineSmall)
        Text("Companion for Media Servarr Sync", color = Palette.Muted, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(32.dp))

        Column(Modifier.widthIn(max = 480.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val connected = state.connectedTo
            if (connected == null) {
                OutlinedTextField(
                    value = state.serverUrl, onValueChange = onServerUrl,
                    label = { Text("Server address") },
                    placeholder = { Text("http://192.168.1.10:5000", fontFamily = Mono) },
                    singleLine = true, enabled = !state.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { onConnect() }),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    "The address you open the web dashboard at. Include the port, and the path if it's behind a reverse proxy.",
                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = onConnect, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                    if (state.busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Connect")
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("SERVER", style = MaterialTheme.typography.labelSmall, color = Palette.Accent)
                        Text(connected.toString(), fontFamily = Mono, style = MaterialTheme.typography.bodyMedium)
                    }
                    TextButton(onClick = onChangeServer, enabled = !state.busy && !state.waitingForPlex) { Text("Change") }
                }
                if (state.insecure) {
                    ErrorRow("This address uses http:// outside your local network, so your password would travel unencrypted. Use https:// for access over the internet.")
                }
                if (state.waitingForPlex) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("Waiting for Plex sign-in…", modifier = Modifier.weight(1f))
                    }
                    Text(
                        "Sign in to Plex in the browser tab, then come back to this app. The Plex page doesn't close by itself, " +
                            "and Android pauses this app while the tab is open, so it finishes signing you in when you return.",
                        color = Palette.Muted, style = MaterialTheme.typography.bodySmall,
                    )
                    TextButton(onClick = onReopenPlex) { Text("Open the Plex page again") }
                    OutlinedButton(onClick = onCancelPlex, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
                } else {
                    OutlinedTextField(
                        value = state.username, onValueChange = onUsername, label = { Text("Username") },
                        singleLine = true, enabled = !state.busy, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    )
                    val password = rememberTextFieldState(state.password)
                    LaunchedEffect(password) { snapshotFlow { password.text.toString() }.collect(onPassword) }
                    OutlinedSecureTextField(
                        state = password, label = { Text("Password") },
                        enabled = !state.busy, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        onKeyboardAction = { onSignIn() },
                    )
                    Button(onClick = onSignIn, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                        if (state.busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Sign in")
                    }
                    if (state.plexAvailable) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            HorizontalDivider(Modifier.weight(1f))
                            Text("  or  ", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                            HorizontalDivider(Modifier.weight(1f))
                        }
                        OutlinedButton(onClick = onPlex, enabled = !state.busy, modifier = Modifier.fillMaxWidth(), colors = accentOutlinedColors()) {
                            Text("Sign in with Plex")
                        }
                    }
                }
            }
            state.error?.let { ErrorRow(it) }
        }
    }
}
