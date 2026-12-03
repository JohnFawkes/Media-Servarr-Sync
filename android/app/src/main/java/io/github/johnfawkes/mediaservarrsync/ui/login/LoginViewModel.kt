package io.github.johnfawkes.mediaservarrsync.ui.login

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import io.github.johnfawkes.mediaservarrsync.data.ServerUrls
import io.github.johnfawkes.mediaservarrsync.data.SignInSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import java.net.InetAddress

data class LoginState(
    val serverUrl: String = "",
    val username: String = "",
    val password: String = "",
    /** Set once the address answered as a Media Servarr Sync server. */
    val connectedTo: HttpUrl? = null,
    val plexAvailable: Boolean = false,
    val busy: Boolean = false,
    val waitingForPlex: Boolean = false,
    val error: String? = null,
) {
    /** http:// to anything but a LAN address would send the password in the clear. */
    val insecure: Boolean get() = connectedTo?.let { it.scheme == "http" && !isPrivateHost(it.host) } ?: false
}

internal fun isPrivateHost(host: String): Boolean {
    if (host == "localhost" || host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".home.arpa")) return true
    if (!host.matches(Regex("""[\d.]+|[0-9a-fA-F:]+"""))) return false     // only literal IPs, no DNS lookups
    return runCatching {
        val a = InetAddress.getByName(host)
        a.isSiteLocalAddress || a.isLoopbackAddress || a.isLinkLocalAddress ||
            (a.address.size == 4 && a.address[0].toInt() and 0xFF == 100 && (a.address[1].toInt() and 0xC0) == 64) // CGNAT/Tailscale
    }.getOrDefault(false)
}

class LoginViewModel(
    private val repo: SignInSource,
    initialServer: String = "",
    private val deviceName: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
    private val pollMillis: Long = 2_000,
) : ViewModel() {
    private val _state = MutableStateFlow(LoginState(serverUrl = initialServer))
    val state: StateFlow<LoginState> = _state.asStateFlow()

    /** URLs the screen should open in a browser tab (Plex sign-in). */
    private val _openUrl = Channel<String>(Channel.BUFFERED)
    val openUrl = _openUrl.receiveAsFlow()

    private var plexJob: Job? = null
    private var plexAuthUrl: String? = null
    private val pokePlex = Channel<Unit>(Channel.CONFLATED)

    fun onServerUrl(v: String) = _state.update { it.copy(serverUrl = v, connectedTo = null, error = null) }
    fun onUsername(v: String) = _state.update { it.copy(username = v, error = null) }
    fun onPassword(v: String) = _state.update { it.copy(password = v, error = null) }
    fun changeServer() { plexJob?.cancel(); _state.update { it.copy(connectedTo = null, waitingForPlex = false, error = null) } }

    fun connect() {
        val base = ServerUrls.normalize(_state.value.serverUrl)
            ?: return _state.update { it.copy(error = "Enter the server's address, like http://192.168.1.10:5000") }
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            when (val r = repo.serverInfo(base)) {
                is ApiResult.Ok -> _state.update {
                    it.copy(busy = false, connectedTo = base, serverUrl = base.toString(), plexAvailable = r.value.plexSignIn)
                }
                is ApiResult.Err -> _state.update { it.copy(busy = false, error = r.message) }
            }
        }
    }

    fun signIn() {
        val s = _state.value
        val base = s.connectedTo ?: return
        if (s.username.isBlank() || s.password.isEmpty()) {
            _state.update { it.copy(error = "Enter your username and password") }
            return
        }
        _state.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            when (val r = repo.signIn(base, s.username.trim(), s.password, deviceName)) {
                is ApiResult.Ok -> _state.update { it.copy(busy = false, password = "") }   // the app switches screens
                is ApiResult.Err -> _state.update { it.copy(busy = false, error = r.message) }
            }
        }
    }

    /**
     * While the Plex page is open in the browser tab this app is in the
     * background, where Android freezes it and can cut its network off. So a
     * poll that gets no answer isn't the end: keep waiting, and poll at once
     * when the user comes back ([onResume]). Only an answer from the server
     * (a refusal, an expired PIN) or running out of polls stops the wait.
     */
    fun signInWithPlex() {
        val base = _state.value.connectedTo ?: return
        plexJob?.cancel()
        _state.update { it.copy(busy = true, error = null) }
        plexJob = viewModelScope.launch {
            val pin = when (val r = repo.plexStart(base)) {
                is ApiResult.Ok -> r.value
                is ApiResult.Err -> { _state.update { it.copy(busy = false, error = r.message) }; return@launch }
            }
            plexAuthUrl = pin.authUrl
            pokePlex.tryReceive()                      // drop a poke from before this sign-in
            _state.update { it.copy(busy = false, waitingForPlex = true) }
            _openUrl.send(pin.authUrl)
            repeat(PLEX_POLLS) {
                withTimeoutOrNull(pollMillis) { pokePlex.receive() }
                when (val r = repo.plexPoll(base, pin, deviceName)) {
                    is ApiResult.Ok -> if (r.value) { _state.update { it.copy(waitingForPlex = false) }; return@launch }
                    is ApiResult.Err -> if (!r.noResponse) {
                        _state.update { it.copy(waitingForPlex = false, error = r.message) }
                        return@launch
                    }
                    // No answer at all, which in the background is expected. Keep waiting.
                }
            }
            _state.update { it.copy(waitingForPlex = false, error = "Plex sign-in timed out. Try again.") }
        }
    }

    /** The app is in front again, usually back from the Plex tab: check straight away. */
    fun onResume() {
        if (_state.value.waitingForPlex) pokePlex.trySend(Unit)
    }

    /** Opens the Plex page again, e.g. after the tab was closed before signing in. */
    fun reopenPlex() {
        val url = plexAuthUrl ?: return
        if (_state.value.waitingForPlex) _openUrl.trySend(url)
    }

    fun cancelPlex() {
        plexJob?.cancel()
        plexAuthUrl = null
        _state.update { it.copy(waitingForPlex = false, busy = false) }
    }

    companion object {
        /** About five minutes of polling while the app is in front. */
        const val PLEX_POLLS = 150
    }
}
