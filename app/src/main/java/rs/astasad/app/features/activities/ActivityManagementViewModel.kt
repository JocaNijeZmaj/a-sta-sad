package rs.astasad.app.features.activities

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import rs.astasad.app.R
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.model.canCreateActivity
import rs.astasad.app.data.model.canManageActivity
import rs.astasad.app.data.repository.ActivityCursor
import rs.astasad.app.data.repository.ActivityFilter
import rs.astasad.app.data.repository.ActivityOrder
import rs.astasad.app.data.repository.ActivityRepository
import rs.astasad.app.data.repository.SchoolRepository

internal data class ActivityManagementState(
    val status: ActivityStatus,
    val date: ActivityDateFilter = ActivityDateFilter.ALL,
    val items: List<ActivityFeedItem> = emptyList(),
    val loading: Boolean = true,
    val hasMore: Boolean = false,
    val error: Int? = null
)

internal class ActivityManagementViewModel(
    private val viewer: UserProfile,
    initialStatus: ActivityStatus,
    private val activities: ActivityRepository,
    private val schools: SchoolRepository,
    private val clock: Clock = Clock.systemUTC()
) : ViewModel() {
    private val _state = MutableStateFlow(ActivityManagementState(initialStatus))
    val state = _state.asStateFlow()
    private val names = mutableMapOf<String, String>()
    private var loaded = emptyList<PromoActivity>()
    private var cursor: ActivityCursor? = null
    private var request: Job? = null

    init { refresh() }

    fun selectStatus(status: ActivityStatus) {
        if (status == _state.value.status) return
        _state.value = _state.value.copy(status = status)
        refresh()
    }

    fun selectDate(date: ActivityDateFilter) {
        _state.value = _state.value.copy(date = date)
        publishItems()
    }

    fun refresh() {
        request?.cancel()
        loaded = emptyList()
        cursor = null
        loadPage()
    }

    fun loadMore() {
        if (cursor != null && request?.isActive != true) loadPage()
    }

    fun retry() {
        if (request?.isActive != true) loadPage()
    }

    private fun loadPage() {
        val status = _state.value.status
        val after = cursor
        _state.value = _state.value.copy(loading = true, error = null)
        publishItems()
        if (!viewer.canCreateActivity()) {
            finish(R.string.activities_error_access)
            return
        }

        val schoolId = viewer.schoolId.takeIf { viewer.role == UserRole.PROFESSOR }
        request = viewModelScope.launch {
            try {
                val page = withTimeoutOrNull(15_000) {
                    activities.listActivityPage(ActivityFilter(status = status, schoolId = schoolId), ActivityOrder.DESCENDING, after)
                }
                if (page == null) {
                    finish(R.string.activities_error_network)
                    return@launch
                }
                val rows = page.activities.filter { it.status == status && viewer.canManageActivity(it) }
                val schoolNames = schools.resolveActivitySchoolNames(rows, names.keys)
                currentCoroutineContext().ensureActive()
                names.putAll(schoolNames)
                loaded = (loaded + rows).distinctBy(PromoActivity::id)
                cursor = page.nextCursor
                finish()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                finish(failure.activityListErrorMessageId())
            }
        }
    }

    private fun finish(error: Int? = null) {
        _state.value = _state.value.copy(loading = false, error = error)
        publishItems()
    }

    private fun publishItems() {
        val state = _state.value
        val now = clock.instant()
        _state.value = state.copy(
            items = loaded.filter { it.matchesActivityDate(state.date, now) }
                .map { ActivityFeedItem(it, names[it.schoolId]) },
            hasMore = cursor != null
        )
    }
}
