package io.github.johnfawkes.mediaservarrsync.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.johnfawkes.mediaservarrsync.data.ApiResult
import io.github.johnfawkes.mediaservarrsync.data.HistoryItem
import io.github.johnfawkes.mediaservarrsync.data.HistoryPage
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class StatusFilter(val api: String?, val label: String) {
    ALL(null, "All"), OK("ok", "OK"), FAILED("error", "Failed")
}

data class HistoryState(
    val items: List<HistoryItem> = emptyList(),
    val filter: StatusFilter = StatusFilter.ALL,
    val query: String = "",
    val page: Int = 0,
    val totalPages: Int = 0,
    val total: Int = 0,
    val retentionDays: Int = 7,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    /** Retries this screen has asked for and not yet seen land. */
    val retryRequested: Set<Long> = emptySet(),
) {
    val canLoadMore: Boolean get() = page in 1 until totalPages
}

/** Narrow view of the repository, so tests can supply a fake. */
interface HistorySource {
    suspend fun history(page: Int, status: String?, query: String?): ApiResult<HistoryPage>
    suspend fun retry(id: Long): ApiResult<io.github.johnfawkes.mediaservarrsync.data.MessageResponse>
}

class HistoryViewModel(
    private val source: HistorySource,
    initialFilter: StatusFilter = StatusFilter.ALL,
) : ViewModel() {
    private val _state = MutableStateFlow(HistoryState(filter = initialFilter))
    val state: StateFlow<HistoryState> = _state.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    private var loadJob: Job? = null
    private var searchJob: Job? = null

    init { reload() }

    fun setFilter(f: StatusFilter) {
        if (f == _state.value.filter) return
        _state.update { it.copy(filter = f) }
        reload()
    }

    fun setQuery(q: String) {
        _state.update { it.copy(query = q) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch { delay(400); reload() }
    }

    fun refresh() = reload(pull = true)

    /** First page again, replacing everything (filter/search change, pull-to-refresh). */
    private fun reload(pull: Boolean = false) {
        loadJob?.cancel()
        _state.update { it.copy(loading = !pull && it.items.isEmpty(), refreshing = pull, error = null) }
        loadJob = viewModelScope.launch {
            val s = _state.value
            when (val r = source.history(1, s.filter.api, s.query)) {
                is ApiResult.Ok -> _state.update { applyFirstPage(it, r.value, replace = true) }
                is ApiResult.Err -> _state.update { it.copy(loading = false, refreshing = false, error = r.message) }
            }
        }
    }

    /** Called every few seconds while the screen is visible: refreshes the first
     *  page in place without disturbing anything already scrolled to. */
    suspend fun silentRefresh() {
        if (loadJob?.isActive == true) return
        val s = _state.value
        val r = source.history(1, s.filter.api, s.query)
        if (r is ApiResult.Ok && _state.value.filter == s.filter && _state.value.query == s.query) {
            _state.update { applyFirstPage(it, r.value, replace = false) }
        }
    }

    fun loadMore() {
        val s = _state.value
        if (!s.canLoadMore || s.loadingMore || loadJob?.isActive == true) return
        _state.update { it.copy(loadingMore = true) }
        loadJob = viewModelScope.launch {
            when (val r = source.history(s.page + 1, s.filter.api, s.query)) {
                is ApiResult.Ok -> _state.update { cur ->
                    val known = cur.items.map { it.id }.toSet()
                    cur.copy(items = cur.items + r.value.items.filter { it.id !in known }, page = r.value.page,
                        totalPages = r.value.totalPages, total = r.value.total, loadingMore = false)
                }
                is ApiResult.Err -> {
                    _state.update { it.copy(loadingMore = false) }
                    _messages.send(r.message)
                }
            }
        }
    }

    fun retry(item: HistoryItem) {
        if (!item.canRetry || item.id in _state.value.retryRequested) return
        _state.update { it.copy(retryRequested = it.retryRequested + item.id) }
        viewModelScope.launch {
            when (val r = source.retry(item.id)) {
                is ApiResult.Ok -> {
                    _messages.send(r.value.message ?: "Retry queued")
                    _state.update { s -> s.copy(items = s.items.map { if (it.id == item.id) it.copy(retrying = true) else it }) }
                }
                is ApiResult.Err -> {
                    _state.update { it.copy(retryRequested = it.retryRequested - item.id) }
                    _messages.send(r.message)
                }
            }
        }
    }

    private fun applyFirstPage(cur: HistoryState, page: HistoryPage, replace: Boolean): HistoryState {
        val fresh = page.items
        val items = if (replace || cur.items.isEmpty()) fresh else {
            // Keep rows already loaded beyond the first page; replace the rest.
            val freshIds = fresh.map { it.id }.toSet()
            val oldest = fresh.minOfOrNull { it.id } ?: Long.MAX_VALUE
            fresh + cur.items.filter { it.id !in freshIds && it.id < oldest }
        }
        // A requested retry has landed once the row shows a retry result.
        val landed = items.filter { it.retryStatus != null }.map { it.id }.toSet()
        return cur.copy(
            items = items, page = if (replace) page.page else maxOf(cur.page, 1),
            totalPages = page.totalPages, total = page.total, retentionDays = page.retentionDays,
            loading = false, refreshing = false, error = null, retryRequested = cur.retryRequested - landed,
        )
    }
}
