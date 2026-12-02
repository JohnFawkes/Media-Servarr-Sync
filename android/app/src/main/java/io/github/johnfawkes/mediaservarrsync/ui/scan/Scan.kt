package io.github.johnfawkes.mediaservarrsync.ui.scan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Photo
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import io.github.johnfawkes.mediaservarrsync.data.LibrariesResponse
import io.github.johnfawkes.mediaservarrsync.data.Library
import io.github.johnfawkes.mediaservarrsync.data.LibraryScanResponse
import io.github.johnfawkes.mediaservarrsync.data.MessageResponse
import io.github.johnfawkes.mediaservarrsync.ui.components.ErrorRow
import io.github.johnfawkes.mediaservarrsync.ui.components.SectionCard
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

data class ScanState(
    val path: String = "",
    val scanningPath: Boolean = false,
    val libraries: List<Library> = emptyList(),
    val librariesError: String? = null,
    val scanningLibrary: String? = null,
)

class ScanViewModel(
    private val scanPath: suspend (String) -> ApiResult<MessageResponse>,
    private val loadLibraries: suspend () -> ApiResult<LibrariesResponse>,
    private val scanLibrary: suspend (String) -> ApiResult<LibraryScanResponse>,
) : ViewModel() {
    private val _state = MutableStateFlow(ScanState())
    val state: StateFlow<ScanState> = _state.asStateFlow()
    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    init { viewModelScope.launch { libraries() } }

    suspend fun libraries() {
        when (val r = loadLibraries()) {
            is ApiResult.Ok -> _state.update { it.copy(libraries = r.value.libraries, librariesError = null) }
            is ApiResult.Err -> _state.update { it.copy(librariesError = r.message) }
        }
    }

    fun onPath(v: String) = _state.update { it.copy(path = v) }

    fun queuePath() {
        val path = _state.value.path.trim()
        if (path.isEmpty() || _state.value.scanningPath) return
        _state.update { it.copy(scanningPath = true) }
        viewModelScope.launch {
            val r = scanPath(path)
            _state.update { it.copy(scanningPath = false, path = if (r is ApiResult.Ok) "" else it.path) }
            _messages.send(when (r) { is ApiResult.Ok -> r.value.message ?: "Scan queued"; is ApiResult.Err -> r.message })
        }
    }

    fun scan(lib: Library) {
        if (_state.value.scanningLibrary != null) return
        _state.update { it.copy(scanningLibrary = lib.id) }
        viewModelScope.launch {
            val r = scanLibrary(lib.id)
            _state.update { it.copy(scanningLibrary = null) }
            _messages.send(when (r) { is ApiResult.Ok -> "Full scan started: ${r.value.library ?: lib.title}"; is ApiResult.Err -> r.message })
        }
    }
}

@Composable
fun ScanContent(state: ScanState, onPath: (String) -> Unit = {}, onQueue: () -> Unit = {}, onScanLibrary: (Library) -> Unit = {}) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionCard("Scan a folder") {
            Text("Use the path as Sonarr or Radarr sees it; the server applies your path mappings.",
                color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(
                value = state.path, onValueChange = onPath, singleLine = true,
                placeholder = { Text("/mnt/media/tv/Show Name", fontFamily = Mono) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { onQueue() }),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            )
            Button(onClick = onQueue, enabled = state.path.isNotBlank() && !state.scanningPath, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                if (state.scanningPath) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Queue scan")
            }
        }
        SectionCard("Full library scan") {
            state.librariesError?.let { ErrorRow(it) }
            if (state.libraries.isEmpty() && state.librariesError == null) {
                Text("No libraries found.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            }
            state.libraries.forEachIndexed { i, lib ->
                if (i > 0) HorizontalDivider()
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        when (lib.type) { "movie" -> Icons.Outlined.Movie; "artist" -> Icons.Outlined.MusicNote; "photo" -> Icons.Outlined.Photo; else -> Icons.Outlined.Tv },
                        null, tint = Palette.Muted, modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Text(lib.title, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { onScanLibrary(lib) }, enabled = state.scanningLibrary == null, colors = accentOutlinedColors()) {
                        if (state.scanningLibrary == lib.id) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text("Scan")
                    }
                }
            }
        }
    }
}
