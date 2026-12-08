package rs.astasad.app.features.activities

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import rs.astasad.app.R
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.Enrollment
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.canManageOwnEnrollments
import rs.astasad.app.data.repository.ActivityRepository
import rs.astasad.app.data.repository.EnrollmentCursor
import rs.astasad.app.data.repository.EnrollmentFailure
import rs.astasad.app.data.repository.EnrollmentRepository
import rs.astasad.app.data.repository.SchoolRepository

internal data class MyEnrollmentRow(val enrollment: Enrollment, val activity: PromoActivity?, val schoolName: String?)

internal data class MyEnrollmentsState(
    val rows: List<MyEnrollmentRow> = emptyList(),
    val loading: Boolean = true,
    val next: EnrollmentCursor? = null,
    val errorId: Int? = null
)

internal class MyEnrollmentsViewModel(
    private val viewer: UserProfile,
    private val enrollments: EnrollmentRepository,
    private val activities: ActivityRepository,
    private val schools: SchoolRepository
) : ViewModel() {
    private val _state = MutableStateFlow(MyEnrollmentsState())
    val state = _state.asStateFlow()
    private var request: Job? = null

    init { refresh() }

    fun refresh() = load(null)
    fun loadMore() { _state.value.next?.let(::load) }

    fun refreshRow(activityId: String) {
        if (request?.isActive == true) return
        if (_state.value.rows.none { it.enrollment.activityId == activityId }) return
        request = viewModelScope.launch {
            try {
                val record = withTimeout(22_000) { enrollments.getOwnEnrollment(activityId) }
                if (record != null && (record.studentId != viewer.id || record.activityId != activityId)) {
                    throw EnrollmentFailure(EnrollmentFailure.Reason.INVALID_DATA)
                }
                val activity = record?.let { loadActivities(listOf(it))[activityId] }
                val school = activity?.let { schools.activitySchoolName(it.schoolId) }
                val others = _state.value.rows.filterNot { it.enrollment.activityId == activityId }
                val rows = if (record == null) others else (others + MyEnrollmentRow(record, activity, school))
                    .sortedWith(compareByDescending<MyEnrollmentRow> { it.enrollment.updatedAt }.thenByDescending { it.enrollment.id })
                _state.value = _state.value.copy(rows = rows, errorId = null)
            } catch (_: TimeoutCancellationException) {
                error(R.string.activity_enrollment_network)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: EnrollmentFailure) {
                if (failure.reason == EnrollmentFailure.Reason.ACCESS) {
                    _state.value = MyEnrollmentsState(loading = false, errorId = failure.reason.messageId())
                } else error(failure.reason.messageId())
            } catch (_: Exception) {
                error(R.string.activity_enrollment_failure)
            }
        }
    }

    private fun load(cursor: EnrollmentCursor?) {
        if (request?.isActive == true) return
        if (!viewer.canManageOwnEnrollments() || !enrollments.isAvailable) {
            val reason = if (viewer.canManageOwnEnrollments()) EnrollmentFailure.Reason.UNAVAILABLE else EnrollmentFailure.Reason.ACCESS
            _state.value = MyEnrollmentsState(loading = false, errorId = reason.messageId())
            return
        }
        _state.value = _state.value.copy(loading = true, errorId = null)
        request = viewModelScope.launch {
            try {
                val page = withTimeout(22_000) { enrollments.listOwnEnrollmentPage(cursor) }
                if (page.items.any { it.studentId != viewer.id }) throw EnrollmentFailure(EnrollmentFailure.Reason.INVALID_DATA)
                val visible = loadActivities(page.items)
                val names = schools.resolveActivitySchoolNames(visible.values.toList(), emptySet())
                val items = page.items.map { entry ->
                    val activity = visible[entry.activityId]
                    MyEnrollmentRow(entry, activity, activity?.schoolId?.let(names::get))
                }
                val previous = if (cursor == null) emptyList() else _state.value.rows
                _state.value = MyEnrollmentsState((previous + items).distinctBy { it.enrollment.id }, false, page.next)
            } catch (_: TimeoutCancellationException) {
                error(R.string.activity_enrollment_network)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: EnrollmentFailure) {
                if (failure.reason == EnrollmentFailure.Reason.ACCESS) {
                    _state.value = MyEnrollmentsState(loading = false, errorId = failure.reason.messageId())
                } else error(failure.reason.messageId())
            } catch (_: Exception) {
                error(R.string.activity_enrollment_failure)
            }
        }
    }

    private fun error(message: Int) {
        _state.value = _state.value.copy(loading = false, errorId = message)
    }

    private suspend fun loadActivities(items: List<Enrollment>): Map<String, PromoActivity> =
        coroutineScope {
            items.map(Enrollment::activityId).distinct().map { id ->
                async {
                    try {
                        withTimeoutOrNull(6_000) { activities.getActivity(id) }
                            ?.takeIf { it.id == id && it.status == ActivityStatus.PUBLISHED }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
            }.awaitAll().filterNotNull().associateBy(PromoActivity::id)
        }
}
