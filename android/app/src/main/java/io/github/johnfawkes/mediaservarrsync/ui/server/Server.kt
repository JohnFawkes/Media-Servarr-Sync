package io.github.johnfawkes.mediaservarrsync.ui.server

import androidx.compose.foundation.Canvas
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import io.github.johnfawkes.mediaservarrsync.data.ServerStats
import io.github.johnfawkes.mediaservarrsync.data.SyncStats
import io.github.johnfawkes.mediaservarrsync.ui.Format
import io.github.johnfawkes.mediaservarrsync.ui.components.ErrorRow
import io.github.johnfawkes.mediaservarrsync.ui.components.SectionCard
import io.github.johnfawkes.mediaservarrsync.ui.theme.Palette
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

data class ServerState(
    val stats: ServerStats? = null,
    val sync: SyncStats? = null,
    val cpuHost: List<Float> = emptyList(), val cpuPlex: List<Float> = emptyList(),
    val ramHost: List<Float> = emptyList(), val ramPlex: List<Float> = emptyList(),
    val error: String? = null,
    val refreshing: Boolean = false,
)

class ServerViewModel(
    private val loadStats: suspend () -> ApiResult<ServerStats>,
    private val loadSync: suspend () -> ApiResult<SyncStats>,
) : ViewModel() {
    private val _state = MutableStateFlow(ServerState())
    val state: StateFlow<ServerState> = _state.asStateFlow()

    // The 5 s poll and a pull can land together; fetching one at a time keeps
    // the sparklines to one sample per reading.
    private val fetching = Mutex()

    /** Pull-to-refresh: the indicator stays up until fresh numbers are in. */
    fun pullRefresh() {
        if (_state.value.refreshing) return
        _state.update { it.copy(refreshing = true) }
        viewModelScope.launch {
            try {
                refresh()
            } finally {
                _state.update { it.copy(refreshing = false) }
            }
        }
    }

    suspend fun refresh() = fetching.withLock {
        val s = loadStats(); val y = loadSync()
        _state.update { cur ->
            val res = (s as? ApiResult.Ok)?.value?.resources
            fun List<Float>.push(v: Double?) = if (v == null) this else (this + v.toFloat()).takeLast(SAMPLES)
            cur.copy(
                stats = (s as? ApiResult.Ok)?.value ?: cur.stats,
                sync = (y as? ApiResult.Ok)?.value ?: cur.sync,
                cpuHost = cur.cpuHost.push(res?.hostCpu), cpuPlex = cur.cpuPlex.push(res?.plexCpu),
                ramHost = cur.ramHost.push(res?.hostRam), ramPlex = cur.ramPlex.push(res?.plexRam),
                error = (s as? ApiResult.Err)?.message ?: (y as? ApiResult.Err)?.message,
            )
        }
    }

    companion object { const val SAMPLES = 30 }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerContent(state: ServerState, onRefresh: () -> Unit = {}) {
    PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            state.error?.let { ErrorRow(it) }
            SectionCard("Plex server") {
                val r = state.stats?.resources
                Meter("CPU", r?.hostCpu, r?.plexCpu, state.cpuHost, state.cpuPlex)
                Spacer(Modifier.height(16.dp))
                Meter("RAM", r?.hostRam, r?.plexRam, state.ramHost, state.ramPlex)
                Spacer(Modifier.height(16.dp))
                val b = state.stats?.bandwidth
                Text("BANDWIDTH", style = MaterialTheme.typography.labelSmall, color = Palette.Muted)
                Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Stat("LAN", b?.let { Format.bytesPerSecond(it.lanBytes) } ?: "–", Palette.Success, Modifier.weight(1f))
                    Stat("WAN", b?.let { Format.bytesPerSecond(it.wanBytes) } ?: "–", Palette.Format, Modifier.weight(1f))
                }
            }
            val sync = state.sync
            SectionCard("Syncs, last ${sync?.retentionDays ?: 7} days") {
                Row(Modifier.fillMaxWidth()) {
                    Stat("Total", sync?.syncs?.total?.toString() ?: "–", Palette.Text, Modifier.weight(1f))
                    Stat("OK", sync?.syncs?.ok?.toString() ?: "–", Palette.Success, Modifier.weight(1f))
                    Stat("Failed", sync?.syncs?.failed?.toString() ?: "–", Palette.Error, Modifier.weight(1f))
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth()) {
                    Stat("Sonarr", sync?.syncs?.sonarr?.toString() ?: "–", Palette.Info, Modifier.weight(1f))
                    Stat("Radarr", sync?.syncs?.radarr?.toString() ?: "–", Palette.Warn, Modifier.weight(1f))
                    Stat("Manual", sync?.syncs?.manual?.toString() ?: "–", Palette.Muted, Modifier.weight(1f))
                }
                Spacer(Modifier.height(12.dp))
                Text("Average sync: ${sync?.syncs?.avgDurationS?.let(Format::seconds) ?: "–"}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            }
            SectionCard("Queue") {
                Row(Modifier.fillMaxWidth()) {
                    Stat("Queued", sync?.queue?.depth?.toString() ?: "–", Palette.Accent, Modifier.weight(1f))
                    Stat("In flight", sync?.queue?.inFlight?.toString() ?: "–", Palette.Text, Modifier.weight(1f))
                    Stat("Deferred", sync?.queue?.deferred?.toString() ?: "–", Palette.Muted, Modifier.weight(1f))
                }
                if (sync != null && !sync.worker.alive) {
                    Spacer(Modifier.height(8.dp)); ErrorRow("The sync worker isn't running. Restart the container.")
                }
            }
        }
    }
}

@Composable
private fun Stat(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(value, style = MaterialTheme.typography.titleLarge, color = color)
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = Palette.Muted)
    }
}

@Composable
private fun Meter(label: String, host: Double?, plex: Double?, hostHist: List<Float>, plexHist: List<Float>) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Palette.Muted, modifier = Modifier.width(40.dp))
        Text("System ${pct(host)}", color = Palette.Info, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.width(16.dp))
        Text("Plex ${pct(plex)}", color = Palette.Accent, style = MaterialTheme.typography.bodyMedium)
    }
    Spacer(Modifier.height(6.dp))
    Sparkline(listOf(hostHist to Palette.Info, plexHist to Palette.Accent), Modifier.fillMaxWidth().height(48.dp))
}

private fun pct(v: Double?) = v?.let { String.format(Locale.US, "%.0f%%", it) } ?: "–"

/** 0–100 % series drawn left to right; the newest sample is at the right edge. */
@Composable
fun Sparkline(series: List<Pair<List<Float>, Color>>, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        drawLine(Palette.Border, Offset(0f, size.height), Offset(size.width, size.height), 1f)
        series.forEach { (values, color) ->
            if (values.size < 2) return@forEach
            val step = size.width / (ServerViewModel.SAMPLES - 1)
            val x0 = size.width - step * (values.size - 1)
            val path = Path()
            values.forEachIndexed { i, v ->
                val x = x0 + i * step
                val y = size.height * (1f - (v.coerceIn(0f, 100f) / 100f))
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(path, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
        }
    }
}
