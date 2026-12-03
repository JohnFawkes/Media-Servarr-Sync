package io.github.johnfawkes.mediaservarrsync.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.johnfawkes.mediaservarrsync.ui.components.ErrorRow
import io.github.johnfawkes.mediaservarrsync.ui.components.SectionCard
import io.github.johnfawkes.mediaservarrsync.ui.theme.Mono
import io.github.johnfawkes.mediaservarrsync.ui.theme.Palette
import io.github.johnfawkes.mediaservarrsync.ui.theme.accentOutlinedColors
import io.github.johnfawkes.mediaservarrsync.update.UpdateState

data class SettingsState(
    val serverUrl: String = "",
    val alertsEnabled: Boolean = true,
    /** Android 13+: the user hasn't allowed notifications, so alerts can't show. */
    val notificationsBlocked: Boolean = false,
    val appVersion: String = "",
)

@Composable
fun SettingsContent(
    state: SettingsState,
    onAlerts: (Boolean) -> Unit = {},
    onAllowNotifications: () -> Unit = {},
    onOpenDashboard: () -> Unit = {},
    onSignOut: () -> Unit = {},
    update: UpdateState? = null,
    updateActions: UpdateActions = UpdateActions(),
) {
    var confirmSignOut by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard("Server") {
            Text(state.serverUrl, fontFamily = Mono, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onOpenDashboard, colors = accentOutlinedColors()) { Text("Open web dashboard") }
        }
        SectionCard("Failed-sync alerts") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Notify me when a sync fails")
                    Text("Checked about every 15 minutes, with a Retry button on the notification.",
                        color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = state.alertsEnabled, onCheckedChange = onAlerts)
            }
            if (state.alertsEnabled && state.notificationsBlocked) {
                Spacer(Modifier.height(10.dp))
                ErrorRow("Notifications are turned off for this app, so alerts can't appear.")
                TextButton(onClick = onAllowNotifications) { Text("Allow notifications") }
            }
        }
        if (update != null) AppUpdateCard(update, updateActions)
        SectionCard("This device") {
            Text("Signing out removes this device's access. You can also sign devices out from the dashboard's Settings page, under Connected apps.",
                color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { confirmSignOut = true }, modifier = Modifier.fillMaxWidth()) { Text("Sign out", color = Palette.Error) }
        }
        Text("Servarr Sync ${state.appVersion}", color = Palette.Muted, style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
    }
    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out?") },
            text = { Text("This device will stop receiving alerts until you sign in again.") },
            confirmButton = { TextButton(onClick = { confirmSignOut = false; onSignOut() }) { Text("Sign out", color = Palette.Error) } },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } },
        )
    }
}
