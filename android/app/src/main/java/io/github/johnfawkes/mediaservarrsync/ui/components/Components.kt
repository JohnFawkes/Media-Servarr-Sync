package io.github.johnfawkes.mediaservarrsync.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.johnfawkes.mediaservarrsync.data.HistoryItem
import io.github.johnfawkes.mediaservarrsync.ui.theme.Palette

/** Green = synced, red = failed, hollow green = failed but fixed by a retry. */
@Composable
fun StatusDot(item: HistoryItem, modifier: Modifier = Modifier) {
    val label = when {
        !item.failed -> "Synced"
        item.fixedByRetry -> "Failed, fixed by retry"
        else -> "Failed"
    }
    val m = modifier.size(10.dp).semantics { contentDescription = label }
    when {
        !item.failed -> Box(m.background(Palette.Success, CircleShape))
        item.fixedByRetry -> Box(m.border(BorderStroke(1.75.dp, Palette.Success), CircleShape))
        else -> Box(m.background(Palette.Error, CircleShape))
    }
}

@Composable
fun Tag(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = color,
        style = MaterialTheme.typography.labelSmall,
        modifier = modifier
            .background(color.copy(alpha = 0.12f), RoundedCornerShape(4.dp))
            .border(1.dp, color.copy(alpha = 0.28f), RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
fun SectionCard(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = Palette.Surface,
        // Explicit: Palette.Surface equals the scheme's surfaceVariant, whose
        // default content colour is the muted grey.
        contentColor = Palette.Text,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, Palette.Border),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title.uppercase(), style = MaterialTheme.typography.labelMedium, color = Palette.Accent)
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
fun MessageState(
    title: String,
    body: String? = null,
    icon: ImageVector = Icons.Outlined.CloudOff,
    action: String? = null,
    onAction: () -> Unit = {},
) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null, tint = Palette.Muted, modifier = Modifier.size(40.dp))
        Spacer(Modifier.height(12.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        if (body != null) {
            Spacer(Modifier.height(6.dp))
            Text(body, color = Palette.Muted, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
        }
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            OutlinedButton(onClick = onAction, colors = io.github.johnfawkes.mediaservarrsync.ui.theme.accentOutlinedColors()) { Text(action) }
        }
    }
}

@Composable
fun ErrorRow(message: String, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .background(Palette.Error.copy(alpha = 0.08f), RoundedCornerShape(6.dp))
            .border(1.dp, Palette.Error.copy(alpha = 0.3f), RoundedCornerShape(6.dp))
            .padding(12.dp),
    ) {
        Text(message, color = Palette.Error, style = MaterialTheme.typography.bodySmall)
    }
}
