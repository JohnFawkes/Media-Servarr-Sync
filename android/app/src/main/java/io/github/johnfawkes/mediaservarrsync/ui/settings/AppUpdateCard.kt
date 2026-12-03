package io.github.johnfawkes.mediaservarrsync.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.github.johnfawkes.mediaservarrsync.ui.Format
import io.github.johnfawkes.mediaservarrsync.ui.components.ErrorRow
import io.github.johnfawkes.mediaservarrsync.ui.components.SectionCard
import io.github.johnfawkes.mediaservarrsync.ui.theme.Mono
import io.github.johnfawkes.mediaservarrsync.ui.theme.Palette
import io.github.johnfawkes.mediaservarrsync.ui.theme.accentOutlinedColors
import io.github.johnfawkes.mediaservarrsync.update.AppUpdate
import io.github.johnfawkes.mediaservarrsync.update.UpdateChannel
import io.github.johnfawkes.mediaservarrsync.update.UpdatePhase
import io.github.johnfawkes.mediaservarrsync.update.UpdateState

/** What the App updates card can ask for; [onOpenLink] opens a URL in the browser. */
data class UpdateActions(
    val onCheck: () -> Unit = {},
    val onDownload: () -> Unit = {},
    val onCancel: () -> Unit = {},
    val onInstall: () -> Unit = {},
    val onOpenLink: (String) -> Unit = {},
)

@Composable
fun AppUpdateCard(state: UpdateState, actions: UpdateActions = UpdateActions()) {
    SectionCard("App updates") {
        Text("Installed: ${state.installed}", fontFamily = Mono, style = MaterialTheme.typography.bodyMedium)
        Text(
            when (state.channel) {
                UpdateChannel.Release -> "Checks this project's GitHub releases."
                UpdateChannel.Dev -> "Dev build: checks the newest android-dev test build."
                null -> "Debug build: updates aren't checked."
            },
            color = Palette.Muted, style = MaterialTheme.typography.bodySmall,
        )
        if (state.channel == null) return@SectionCard
        Spacer(Modifier.height(12.dp))
        when (val p = state.phase) {
            UpdatePhase.Idle -> CheckButton(actions.onCheck)
            UpdatePhase.Checking -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = Palette.Accent)
                Spacer(Modifier.width(10.dp))
                Text("Checking for updates…")
            }
            is UpdatePhase.UpToDate -> {
                Status("You're up to date. ${p.latest} is the newest version.", Palette.Success)
                CheckButton(actions.onCheck, "Check again")
            }
            UpdatePhase.NoDownload -> {
                Status("No app download has been published yet.", Palette.Muted)
                CheckButton(actions.onCheck, "Check again")
            }
            is UpdatePhase.CheckFailed -> {
                ErrorRow(p.message)
                Spacer(Modifier.height(8.dp))
                CheckButton(actions.onCheck, "Try again")
            }
            is UpdatePhase.Available -> {
                Status("${p.update.version} is available${size(p.update)}.", Palette.Accent)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = actions.onDownload, colors = accentButton()) { Text("Download and install") }
                    TextButton(onClick = { actions.onOpenLink(p.update.pageUrl) }) { Text("What's new") }
                }
            }
            is UpdatePhase.Downloading -> {
                val label = when {
                    p.waiting -> "Waiting for a connection…"
                    p.percent != null -> "Downloading ${p.update.version}… ${p.percent}%"
                    else -> "Downloading ${p.update.version}…"
                }
                Text(label)
                Spacer(Modifier.height(8.dp))
                if (p.percent != null) {
                    LinearProgressIndicator(progress = { p.percent / 100f }, modifier = Modifier.fillMaxWidth(), color = Palette.Accent)
                } else {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = Palette.Accent)
                }
                TextButton(onClick = actions.onCancel) { Text("Cancel") }
            }
            is UpdatePhase.Downloaded -> {
                Status("${p.update.version} is downloaded.", Palette.Success)
                if (state.needsInstallPermission) {
                    Text(
                        "Android asks you to let Servarr Sync install apps the first time. Allow it, come back, then tap Install.",
                        color = Palette.Muted, style = MaterialTheme.typography.bodySmall,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Button(onClick = actions.onInstall, colors = accentButton()) { Text("Install") }
            }
            is UpdatePhase.DownloadFailed -> {
                ErrorRow(p.message)
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = actions.onDownload, colors = accentOutlinedColors()) { Text("Try again") }
                    TextButton(onClick = { actions.onOpenLink(p.update.apkUrl) }) { Text("Download in browser") }
                }
            }
        }
    }
}

@Composable
private fun CheckButton(onClick: () -> Unit, label: String = "Check for updates") {
    OutlinedButton(onClick = onClick, colors = accentOutlinedColors()) { Text(label) }
}

@Composable
private fun Status(text: String, color: Color) {
    Column {
        Text(text, color = color, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun accentButton() = ButtonDefaults.buttonColors(containerColor = Palette.Accent, contentColor = Palette.Bg)

private fun size(update: AppUpdate) = if (update.size > 0) " (${Format.bytes(update.size)})" else ""
