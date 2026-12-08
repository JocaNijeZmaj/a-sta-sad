package rs.astasad.app.features.activities

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.time.Clock
import java.time.Instant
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
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.repository.ActivityCursor
import rs.astasad.app.data.repository.ActivityFailure
import rs.astasad.app.data.repository.ActivityFilter
import rs.astasad.app.data.repository.ActivityOrder
import rs.astasad.app.data.repository.ActivityRepository
import rs.astasad.app.data.repository.SchoolRepository
import rs.astasad.app.data.repository.matchesActivitySearch

internal enum class ActivityDateFilter { ALL, UPCOMING, PAST }

internal data class ActivityFeedFilters(
    val search: String = "",
    val schoolId: String? = null,
    val type: ActivityType? = null,
    val date: ActivityDateFilter = ActivityDateFilter.ALL,
    val order: ActivityOrder = ActivityOrder.ASCENDING
) {
    fun repositoryFilter() = ActivityFilter(schoolId = schoolId, type = type, status = ActivityStatus.PUBLISHED)
}

internal data class ActivityFeedItem(val activity: PromoActivity, val schoolName: String?)
internal data class ActivitySchoolOption(val id: String, val name: String)

internal data class ActivityFeedState(
    val filters: ActivityFeedFilters = ActivityFeedFilters(),
    val schoolOptions: List<ActivitySchoolOption> = emptyList(),
    val items: List<ActivityFeedItem> = emptyList(),
    val isLoading: Boolean = true,
    val isLoadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val errorMessageId: Int? = null
)

internal class ActivityFeedViewModel(
    private val activities: ActivityRepository,
    private val schools: SchoolRepository,
    private val clock: Clock = Clock.systemUTC()
) : ViewModel() {
    private val _state = MutableStateFlow(ActivityFeedState())
    val state = _state.asStateFlow()
    private var request: Job? = null
    private var cursor: ActivityCursor? = null
    private var loaded = emptyList<PromoActivity>()
    private val names = mutableMapOf<String, String>()

    init {
        loadPage(append = false)
        viewModelScope.launch {
            val catalog = schoolLookup { schools.listSchools() }.orEmpty()
            for (school in catalog) {
                if (school.name.isNotBlank()) names[school.id] = school.name
            }
            publishResults()
        }
    }

    fun updateFilters(filters: ActivityFeedFilters) {
        val previous = _state.value.filters
        if (previous == filters) return
        _state.value = _state.value.copy(filters = filters)
        if (previous.repositoryFilter() != filters.repositoryFilter() || previous.order != filters.order) {
            request?.cancel()
            loadPage(append = false)
        } else {
            publishResults()
        }
    }

    fun refresh() {
        request?.cancel()
        loadPage(append = false)
    }

    fun retry() {
        if (request?.isActive == true) return
        loadPage(append = cursor != null)
    }

    fun loadMore() {
        if (cursor != null && request?.isActive != true) loadPage(append = true)
    }

    private fun loadPage(append: Boolean) {
        if (!append) {
            cursor = null
            loaded = emptyList()
        }
        val after = cursor
        val filters = _state.value.filters
        publishResults(isLoading = !append, isLoadingMore = append, errorMessageId = null)
        request = viewModelScope.launch {
            try {
                val page = withTimeoutOrNull(FEED_TIMEOUT_MS) {
                    activities.listActivityPage(filters.repositoryFilter(), filters.order, after)
                }
                if (page == null) {
                    publishResults(isLoading = false, isLoadingMore = false, errorMessageId = R.string.activities_error_network)
                    return@launch
                }
                val resolved = schools.resolveActivitySchoolNames(page.activities, names.keys)
                currentCoroutineContext().ensureActive()
                names.putAll(resolved)
                loaded = (loaded + page.activities).distinctBy { it.id }
                cursor = page.nextCursor
                publishResults(isLoading = false, isLoadingMore = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                publishResults(isLoading = false, isLoadingMore = false, errorMessageId = failure.activityListErrorMessageId())
            }
        }
    }

    private fun publishResults(
        isLoading: Boolean = _state.value.isLoading,
        isLoadingMore: Boolean = _state.value.isLoadingMore,
        errorMessageId: Int? = _state.value.errorMessageId
    ) {
        val filters = _state.value.filters
        val term = filters.search.trim()
        val now = clock.instant()
        val matching = loaded.filter { activity ->
            activity.matchesActivityDate(filters.date, now) && activity.matchesActivitySearch(term)
        }
        _state.value = ActivityFeedState(
            filters = filters,
            schoolOptions = names.map { (id, name) -> ActivitySchoolOption(id, name) }
                .sortedWith(compareBy(ActivitySchoolOption::name, ActivitySchoolOption::id)),
            items = matching.map { ActivityFeedItem(it, names[it.schoolId]) },
            isLoading = isLoading,
            isLoadingMore = isLoadingMore,
            hasMore = cursor != null,
            errorMessageId = errorMessageId
        )
    }

    private suspend fun <T> schoolLookup(operation: suspend () -> T): T? =
        try {
            withTimeoutOrNull(SCHOOL_TIMEOUT_MS) { operation() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

    private companion object {
        const val FEED_TIMEOUT_MS = 15_000L
        const val SCHOOL_TIMEOUT_MS = 5_000L
    }
}

internal fun PromoActivity.matchesActivityDate(date: ActivityDateFilter, now: Instant): Boolean = when (date) {
    ActivityDateFilter.ALL -> true
    ActivityDateFilter.UPCOMING -> endsAt.isAfter(now)
    ActivityDateFilter.PAST -> !endsAt.isAfter(now)
}

internal fun Exception.activityListErrorMessageId(): Int = when ((this as? ActivityFailure)?.reason) {
    ActivityFailure.Reason.UNAUTHENTICATED, ActivityFailure.Reason.PERMISSION_DENIED -> R.string.activities_error_access
    ActivityFailure.Reason.UNAVAILABLE -> R.string.activities_error_network
    ActivityFailure.Reason.CONFIGURATION_UNAVAILABLE -> R.string.activities_error_configuration
    ActivityFailure.Reason.MALFORMED_DOCUMENT -> R.string.activities_error_data
    else -> R.string.activities_error_generic
}
