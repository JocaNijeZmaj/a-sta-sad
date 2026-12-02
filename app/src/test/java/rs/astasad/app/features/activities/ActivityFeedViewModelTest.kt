package rs.astasad.app.features.activities

import androidx.lifecycle.viewModelScope
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import rs.astasad.app.R
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.model.School
import rs.astasad.app.data.repository.ActivityDetails
import rs.astasad.app.data.repository.ActivityCursor
import rs.astasad.app.data.repository.ActivityFailure
import rs.astasad.app.data.repository.ActivityFilter
import rs.astasad.app.data.repository.ActivityOrder
import rs.astasad.app.data.repository.ActivityPage
import rs.astasad.app.data.repository.ActivityRepository
import rs.astasad.app.data.repository.SchoolDetails
import rs.astasad.app.data.repository.SchoolRepository
import rs.astasad.app.ui.components.activitySchedule
import rs.astasad.app.ui.components.availableSeatsAt

@OptIn(ExperimentalCoroutinesApi::class)
class ActivityFeedViewModelTest {
    private val start = Instant.parse("2026-12-08T09:00:00Z")
    private val workshop = PromoActivity(
        "activity", "school", "professor", "Radionica", "Praktična vežba", ActivityType.WORKSHOP,
        start, start.plusSeconds(7200), "Laboratorija", 12, 0, ActivityStatus.PUBLISHED,
        Instant.EPOCH, Instant.EPOCH, reservedSeatCount = 4
    )
    private val activities = FakeActivities()
    private val schools = FakeSchools()
    private lateinit var viewModel: ActivityFeedViewModel

    @Before
    fun setUp() { Dispatchers.setMain(StandardTestDispatcher()) }

    @After
    fun tearDown() {
        if (::viewModel.isInitialized) viewModel.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun startsLoadingThenKeepsOrderAndResolvesEachSchoolOnce() = runTest {
        val pending = CompletableDeferred<List<PromoActivity>>()
        activities.fetch = { pending.await() }
        val school = School("school", "Akademija", "Grad", "Opis", Instant.EPOCH, Instant.EPOCH)
        schools.lookup = { if (it == school.id) school else null }
        startFeed()
        runCurrent()
        assertTrue(viewModel.state.value.isLoading)
        viewModel.retry()
        assertEquals(listOf(ActivityFilter(status = ActivityStatus.PUBLISHED)), activities.requests.map { it.first })
        val sameSchool = workshop.copy(id = "same-school")
        val missingSchool = workshop.copy(id = "missing-school", schoolId = "missing")
        pending.complete(listOf(workshop, missingSchool, sameSchool))
        runCurrent()
        assertEquals(listOf("school", "missing"), schools.requests)
        assertEquals(
            listOf(
                ActivityFeedItem(workshop, "Akademija"),
                ActivityFeedItem(missingSchool, null),
                ActivityFeedItem(sameSchool, "Akademija")
            ),
            viewModel.state.value.items
        )
    }

    @Test
    fun emptyPageCanRefreshWithoutLookingUpSchools() = runTest {
        startFeed()
        runCurrent()
        assertFalse(viewModel.state.value.isLoading)
        assertTrue(viewModel.state.value.items.isEmpty())
        assertEquals(emptyList<String>(), schools.requests)
        viewModel.retry()
        runCurrent()
        assertTrue(viewModel.state.value.items.isEmpty())
        assertEquals(List(2) { ActivityFilter(status = ActivityStatus.PUBLISHED) }, activities.requests.map { it.first })
    }

    @Test
    fun offlineErrorCanRetryAndSchoolLookupErrorKeepsTheCard() = runTest {
        activities.fetch = { throw ActivityFailure(ActivityFailure.Reason.UNAVAILABLE) }
        startFeed()
        runCurrent()
        assertEquals(R.string.activities_error_network, viewModel.state.value.errorMessageId)
        activities.fetch = { listOf(workshop) }
        schools.lookup = { error("Unavailable catalog") }
        viewModel.retry()
        assertTrue(viewModel.state.value.isLoading)
        runCurrent()
        assertEquals(listOf(ActivityFeedItem(workshop, null)), viewModel.state.value.items)
        assertEquals(List(2) { ActivityFilter(status = ActivityStatus.PUBLISHED) }, activities.requests.map { it.first })
    }

    @Test
    fun permissionAndMalformedErrorsAreDistinctAndLoadingTimesOut() = runTest {
        activities.fetch = { throw ActivityFailure(ActivityFailure.Reason.PERMISSION_DENIED) }
        startFeed()
        runCurrent()
        assertEquals(R.string.activities_error_access, viewModel.state.value.errorMessageId)
        activities.fetch = { throw ActivityFailure(ActivityFailure.Reason.MALFORMED_DOCUMENT) }
        viewModel.retry()
        runCurrent()
        assertEquals(R.string.activities_error_data, viewModel.state.value.errorMessageId)
        activities.fetch = { awaitCancellation() }
        viewModel.retry()
        runCurrent()
        advanceTimeBy(15_001)
        assertEquals(R.string.activities_error_network, viewModel.state.value.errorMessageId)
    }

    @Test
    fun hungSchoolLookupFallsBackWithoutHidingActivities() = runTest {
        activities.fetch = { listOf(workshop) }
        schools.lookup = { awaitCancellation() }
        startFeed()
        advanceTimeBy(5_001)
        assertEquals(listOf(ActivityFeedItem(workshop, null)), viewModel.state.value.items)
    }

    @Test
    fun cardDatesUseBelgradeTimeAndShowBothDatesAcrossMidnight() {
        assertEquals("8. 12. 2026. u 10:00 – 12:00", activitySchedule(start, workshop.endsAt))
        val summer = Instant.parse("2026-07-17T21:00:00Z")
        assertEquals("17. 7. 2026. u 23:00 – 18. 7. 2026. u 01:00", activitySchedule(summer, summer.plusSeconds(7200)))
    }

    @Test
    fun cardShowsAvailableSeatsOnlyForUpcomingPublishedActivitiesWithKnownCounts() {
        val before = start.minusSeconds(1)
        assertEquals(8, workshop.availableSeatsAt(before))
        assertEquals(0, workshop.copy(reservedSeatCount = 12).availableSeatsAt(before))
        assertNull(workshop.availableSeatsAt(start))
        assertNull(workshop.copy(reservedSeatCount = null).availableSeatsAt(before))
        assertNull(workshop.copy(reservedSeatCount = 13).availableSeatsAt(before))
        assertNull(workshop.copy(status = ActivityStatus.CANCELLED).availableSeatsAt(before))
    }

    @Test
    fun searchUpdatesLocallyForTitleDescriptionWhitespaceAndEmptyResults() = runTest {
        val other = workshop.copy(id = "other", title = "Sajam", description = "Izaberi studijski program")
        activities.fetch = { listOf(workshop, other) }
        startFeed()
        runCurrent()
        viewModel.updateFilters(ActivityFeedFilters(search = "   RADIONICA "))
        assertEquals(listOf("activity"), visibleIds())
        viewModel.updateFilters(ActivityFeedFilters(search = " sTuDijSki "))
        assertEquals(listOf("other"), visibleIds())
        viewModel.updateFilters(ActivityFeedFilters(search = "ne postoji"))
        assertTrue(visibleIds().isEmpty())
        viewModel.updateFilters(ActivityFeedFilters(search = "  "))
        assertEquals(listOf("activity", "other"), visibleIds())
        assertEquals(1, activities.requests.size)
    }

    @Test
    fun endTimeIsInclusiveForPastAndResetRestoresAllCriteria() = runTest {
        val past = workshop.copy(id = "past", startsAt = start.minusSeconds(100), endsAt = start.minusSeconds(1))
        val boundary = workshop.copy(id = "boundary", startsAt = start.minusSeconds(50), endsAt = start)
        val ongoing = workshop.copy(id = "ongoing", startsAt = start.minusSeconds(10), endsAt = start.plusSeconds(1))
        val future = workshop.copy(id = "future", startsAt = start.plusSeconds(10))
        val all = listOf(past, boundary, ongoing, future)
        activities.page = { filter, order, _ ->
            val rows = if (filter.schoolId == "school" && filter.type == ActivityType.WORKSHOP) listOf(boundary, ongoing) else all
            ActivityPage(if (order == ActivityOrder.DESCENDING) rows.reversed() else rows)
        }
        startFeed()
        runCurrent()
        val filters = ActivityFeedFilters(" PRAKTIČNA ", "school", ActivityType.WORKSHOP, ActivityDateFilter.UPCOMING, ActivityOrder.DESCENDING)
        viewModel.updateFilters(filters)
        runCurrent()
        assertEquals(listOf("ongoing"), visibleIds())
        assertEquals(Triple(ActivityFilter(schoolId = "school", type = ActivityType.WORKSHOP, status = ActivityStatus.PUBLISHED),
            ActivityOrder.DESCENDING, null), activities.requests.last())
        viewModel.updateFilters(filters.copy(date = ActivityDateFilter.PAST))
        assertEquals(listOf("boundary"), visibleIds())
        assertEquals(2, activities.requests.size)
        viewModel.updateFilters(ActivityFeedFilters(date = ActivityDateFilter.PAST))
        runCurrent()
        assertEquals(listOf("past", "boundary"), visibleIds())
        viewModel.updateFilters(ActivityFeedFilters())
        assertEquals(listOf("past", "boundary", "ongoing", "future"), visibleIds())
        assertEquals(ActivityFeedFilters(), viewModel.state.value.filters)
    }

    @Test
    fun sortingUsesBothServerOrdersAndPreservesTiesInTheirReturnedOrder() = runTest {
        val later = workshop.copy(id = "late", startsAt = start.plusSeconds(1))
        val tied = workshop.copy(id = "tied")
        activities.page = { _, order, _ ->
            val ascending = listOf(workshop, tied, later)
            ActivityPage(if (order == ActivityOrder.ASCENDING) ascending else ascending.reversed())
        }
        startFeed()
        runCurrent()
        assertEquals(listOf("activity", "tied", "late"), visibleIds())
        viewModel.updateFilters(ActivityFeedFilters(order = ActivityOrder.DESCENDING))
        runCurrent()
        assertEquals(listOf("late", "tied", "activity"), visibleIds())
        assertEquals(listOf(ActivityOrder.ASCENDING, ActivityOrder.DESCENDING), activities.requests.map { it.second })
    }

    @Test
    fun emptyFilteredPageOffersMoreAndRetryKeepsCursorAndLocalSearch() = runTest {
        val next = ActivityCursor(start, workshop.id)
        val match = workshop.copy(id = "second", title = "Drugi rezultat")
        var failsOnce = true
        activities.page = { _, _, after ->
            when {
                after == null -> ActivityPage(listOf(workshop), next)
                failsOnce -> {
                    failsOnce = false
                    throw ActivityFailure(ActivityFailure.Reason.UNAVAILABLE)
                }
                else -> ActivityPage(listOf(workshop, match))
            }
        }
        startFeed()
        runCurrent()
        viewModel.updateFilters(ActivityFeedFilters(search = "drugi"))
        assertTrue(visibleIds().isEmpty())
        assertTrue(viewModel.state.value.hasMore)
        viewModel.loadMore()
        assertTrue(viewModel.state.value.isLoadingMore)
        runCurrent()
        assertEquals(R.string.activities_error_network, viewModel.state.value.errorMessageId)
        assertTrue(viewModel.state.value.hasMore)
        viewModel.retry()
        runCurrent()
        assertEquals(listOf("second"), visibleIds())
        assertFalse(viewModel.state.value.hasMore)
        assertEquals(listOf(null, next, next), activities.requests.map { it.third })
        assertTrue(activities.requests.all { it.first.status == ActivityStatus.PUBLISHED && it.first.search == null })
        viewModel.updateFilters(ActivityFeedFilters())
        assertEquals(listOf("activity", "second"), visibleIds())
    }

    @Test
    fun changingSchoolCancelsObsoleteRequestAndRestartsAtFirstPage() = runTest {
        val page = CompletableDeferred<ActivityPage>()
        activities.page = { filter, _, _ ->
            if (filter.schoolId == null) page.await() else ActivityPage(listOf(workshop.copy(id = "requested")))
        }
        startFeed()
        runCurrent()
        viewModel.updateFilters(ActivityFeedFilters(schoolId = "school"))
        runCurrent()
        page.complete(ActivityPage(listOf(workshop)))
        runCurrent()
        assertEquals(listOf("requested"), visibleIds())
        assertTrue(activities.requests.all { it.third == null })
    }

    private fun visibleIds() = viewModel.state.value.items.map { it.activity.id }

    private fun startFeed() {
        viewModel = ActivityFeedViewModel(activities, schools, Clock.fixed(start, ZoneOffset.UTC))
    }

    private class FakeActivities : ActivityRepository {
        val requests = mutableListOf<Triple<ActivityFilter, ActivityOrder, ActivityCursor?>>()
        var fetch: suspend () -> List<PromoActivity> = { emptyList() }
        var page: suspend (ActivityFilter, ActivityOrder, ActivityCursor?) -> ActivityPage = { _, _, _ -> ActivityPage(fetch()) }
        override suspend fun listActivities(filter: ActivityFilter): List<PromoActivity> = error("Feed uses pages")
        override suspend fun listActivityPage(filter: ActivityFilter, order: ActivityOrder, after: ActivityCursor?): ActivityPage {
            requests += Triple(filter, order, after)
            return page(filter, order, after)
        }
        override suspend fun getActivity(activityId: String): PromoActivity? = error("Outside ACT-01")
        override suspend fun createActivity(details: ActivityDetails, targetSchoolId: String?): PromoActivity = error("Read-only")
        override suspend fun updateActivity(activityId: String, details: ActivityDetails, expectedUpdatedAt: Instant?): Unit = error("Read-only")
        override suspend fun cancelActivity(activityId: String, expectedUpdatedAt: Instant?): Unit = error("Read-only")
        override suspend fun removeActivity(activityId: String, expectedUpdatedAt: Instant?): Unit = error("Read-only")
    }

    private class FakeSchools : SchoolRepository {
        val requests = mutableListOf<String>()
        var lookup: suspend (String) -> School? = { null }
        override suspend fun getSchool(schoolId: String): School? {
            requests += schoolId
            return lookup(schoolId)
        }
        override suspend fun listSchools(): List<School> = error("Outside ACT-01")
        override suspend fun createSchool(details: SchoolDetails): School = error("Read-only")
        override suspend fun updateSchool(schoolId: String, details: SchoolDetails): Unit = error("Read-only")
        override suspend fun deleteSchool(schoolId: String): Unit = error("Read-only")
    }
}
