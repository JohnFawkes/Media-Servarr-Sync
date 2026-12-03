package io.github.johnfawkes.mediaservarrsync.update

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

sealed interface UpdatePhase {
    data object Idle : UpdatePhase
    data object Checking : UpdatePhase
    data class UpToDate(val latest: String) : UpdatePhase
    data object NoDownload : UpdatePhase
    data class CheckFailed(val message: String) : UpdatePhase
    data class Available(val update: AppUpdate) : UpdatePhase
    data class Downloading(val update: AppUpdate, val percent: Int? = null, val waiting: Boolean = false) : UpdatePhase
    data class Downloaded(val update: AppUpdate) : UpdatePhase
    data class DownloadFailed(val update: AppUpdate, val message: String) : UpdatePhase
}

data class UpdateState(
    val installed: String = "",
    val channel: UpdateChannel? = UpdateChannel.Release,
    val phase: UpdatePhase = UpdatePhase.Idle,
    /** Android will ask the user to let this app install apps before the update goes in. */
    val needsInstallPermission: Boolean = false,
)

/**
 * Settings → App updates: check GitHub, download the APK, then open the
 * system installer. Scoped to the activity, so a download keeps reporting
 * progress while the user is on another tab.
 */
class UpdateViewModel(
    installed: InstalledApp,
    private val lookUp: suspend () -> ApiResult<UpdateCheck>,
    private val downloads: ApkDownloads,
    private val pollMillis: Long = 500,
) : ViewModel() {
    private val _state = MutableStateFlow(UpdateState(installed.versionName, installed.channel))
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private var downloadId: Long? = null
    private var file: File? = null
    private var polling: Job? = null

    private val phase get() = _state.value.phase
    private fun set(p: UpdatePhase) = _state.update { it.copy(phase = p) }

    fun check() {
        if (phase is UpdatePhase.Checking || phase is UpdatePhase.Downloading) return
        set(UpdatePhase.Checking)
        viewModelScope.launch {
            set(
                when (val r = lookUp()) {
                    is ApiResult.Ok -> when (val c = r.value) {
                        is UpdateCheck.Available -> UpdatePhase.Available(c.update)
                        is UpdateCheck.UpToDate -> UpdatePhase.UpToDate(c.latest)
                        UpdateCheck.NoDownload -> UpdatePhase.NoDownload
                    }
                    is ApiResult.Err -> UpdatePhase.CheckFailed(r.message)
                },
            )
        }
    }

    fun download() {
        val update = when (val p = phase) {
            is UpdatePhase.Available -> p.update
            is UpdatePhase.DownloadFailed -> p.update
            is UpdatePhase.Downloaded -> p.update
            else -> return
        }
        if (polling?.isActive == true) return
        val id = try {
            downloads.start(update)
        } catch (e: Exception) {
            // Storage unavailable, or DownloadManager refused the request.
            set(UpdatePhase.DownloadFailed(update, "Couldn't start the download. Try downloading it in your browser."))
            return
        }
        downloadId = id
        file = null
        set(UpdatePhase.Downloading(update))
        polling = viewModelScope.launch {
            while (true) {
                when (val s = downloads.status(id)) {
                    is DownloadStatus.Running -> set(UpdatePhase.Downloading(update, s.percent, s.waiting))
                    is DownloadStatus.Done -> {
                        file = s.file
                        downloadId = null
                        set(UpdatePhase.Downloaded(update))
                        install()
                        return@launch
                    }
                    is DownloadStatus.Failed -> {
                        downloadId = null
                        set(UpdatePhase.DownloadFailed(update, s.message))
                        return@launch
                    }
                    DownloadStatus.Gone -> {
                        downloadId = null
                        set(UpdatePhase.Available(update))
                        return@launch
                    }
                }
                delay(pollMillis)
            }
        }
    }

    fun cancel() {
        val p = phase as? UpdatePhase.Downloading ?: return
        polling?.cancel()
        downloadId?.let(downloads::cancel)
        downloadId = null
        set(UpdatePhase.Available(p.update))
    }

    /** Opens the installer; called by itself once a download finishes, and by the Install button. */
    fun install() {
        val p = phase as? UpdatePhase.Downloaded ?: return
        val f = file ?: return
        _state.update { it.copy(needsInstallPermission = !downloads.installAllowed()) }
        if (!downloads.install(f)) {
            set(UpdatePhase.DownloadFailed(p.update, "Nothing on this phone could open the update. Try downloading it in your browser."))
        }
    }
}
