package io.github.johnfawkes.mediaservarrsync.ui.nowplaying

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import coil3.compose.AsyncImage
import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import io.github.johnfawkes.mediaservarrsync.data.PlaySession
import io.github.johnfawkes.mediaservarrsync.data.SessionsResponse
import io.github.johnfawkes.mediaservarrsync.ui.Format
import io.github.johnfawkes.mediaservarrsync.ui.components.MessageState
import io.github.johnfawkes.mediaservarrsync.ui.components.SectionCard
import io.github.johnfawkes.mediaservarrsync.ui.components.Tag
import io.github.johnfawkes.mediaservarrsync.ui.theme.Palette
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class NowPlayingState(
    val sessions: List<PlaySession> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
)

class NowPlayingViewModel(private val load: suspend () -> ApiResult<SessionsResponse>) : ViewModel() {
    private val _state = MutableStateFlow(NowPlayingState())
    val state: StateFlow<NowPlayingState> = _state.asStateFlow()

    suspend fun refresh() {
        when (val r = load()) {
            is ApiResult.Ok -> _state.update { NowPlayingState(r.value.sessions, loading = false) }
            is ApiResult.Err -> _state.update { it.copy(loading = false, error = r.message) }
        }
    }
}

@Composable
fun NowPlayingContent(state: NowPlayingState, thumbUrl: (String) -> String? = { null }) {
    when {
        state.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        state.sessions.isEmpty() && state.error != null -> MessageState("Couldn't reach Plex", state.error)
        state.sessions.isEmpty() -> MessageState("Nothing playing", "Active Plex streams show up here.", icon = Icons.Outlined.Tv)
        else -> LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text("${state.sessions.size} ${if (state.sessions.size == 1) "stream" else "streams"}",
                    color = Palette.Muted, style = MaterialTheme.typography.labelSmall)
            }
            items(state.sessions, key = { it.sessionId }) { SessionCard(it, thumbUrl) }
        }
    }
}

@Composable
private fun SessionCard(s: PlaySession, thumbUrl: (String) -> String?) {
    SectionCard(title = s.user.ifBlank { "Unknown user" }) {
        Row {
            val url = s.thumbKey?.let(thumbUrl)
            Box(Modifier.size(width = 64.dp, height = 96.dp).clip(RoundedCornerShape(4.dp)).background(Palette.SurfaceHigh)) {
                if (url != null) AsyncImage(url, s.showTitle ?: s.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                val headline = if (s.type == "episode" && s.showTitle != null) s.showTitle else s.title
                Text(headline, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val sub = when {
                    s.type == "episode" -> listOfNotNull(s.seasonEpisode, s.title).joinToString(" · ")
                    s.year != null -> s.year.toString()
                    else -> ""
                }
                if (sub.isNotBlank()) Text(sub, color = Palette.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val transcode = s.streamType.contains("Transcode")
                    Tag(s.streamType.ifBlank { "Direct Play" }, if (transcode) Palette.Warn else Palette.Success)
                    s.videoResolution?.takeIf { it.isNotBlank() }?.let { Tag(it.uppercase().let { r -> if (r.all(Char::isDigit)) "${r}p" else r }, Palette.Info) }
                    s.bitrateKbps?.let { Tag(String.format(java.util.Locale.US, "%.1f Mbps", it / 1000.0), Palette.Format) }
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (s.state == "paused") Icons.Outlined.Pause else Icons.Outlined.PlayArrow, s.state,
                        tint = Palette.Accent, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    LinearProgressIndicator(
                        progress = { (s.progressPct / 100.0).toFloat().coerceIn(0f, 1f) },
                        modifier = Modifier.weight(1f), color = Palette.Accent, trackColor = Palette.Border,
                    )
                }
                if (s.durationMs > 0) {
                    Text("${Format.duration(s.viewOffsetMs)} / ${Format.duration(s.durationMs)}",
                        color = Palette.Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 2.dp))
                }
                val player = listOf(s.playerDevice, s.playerProduct).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                if (player.isNotBlank()) Text(player, color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
