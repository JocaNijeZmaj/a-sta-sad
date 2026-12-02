package rs.astasad.app.data.demo

import java.time.Instant
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.repository.ActivityCursor
import rs.astasad.app.data.repository.ActivityDetails
import rs.astasad.app.data.repository.ActivityFilter
import rs.astasad.app.data.repository.ActivityOrder
import rs.astasad.app.data.repository.ActivityPage
import rs.astasad.app.data.repository.ActivityRepository
import rs.astasad.app.data.repository.searchActivityPage

internal class FakeActivityRepository : ActivityRepository {
    override suspend fun listActivities(filter: ActivityFilter): List<PromoActivity> =
        listActivityPage(filter).activities

    override suspend fun listActivityPage(filter: ActivityFilter, order: ActivityOrder, after: ActivityCursor?): ActivityPage {
        val comparator = compareBy(PromoActivity::startsAt, PromoActivity::id)
        val ordered = DemoData.publishedActivities
            .filter { activity ->
                (filter.schoolId == null || filter.schoolId == activity.schoolId) &&
                    (filter.type == null || filter.type == activity.type) &&
                    (filter.status == null || filter.status == activity.status) &&
                    (filter.startsFrom == null || activity.startsAt >= filter.startsFrom) &&
                    (filter.startsBefore == null || activity.startsAt < filter.startsBefore)
            }
            .sortedWith(if (order == ActivityOrder.ASCENDING) comparator else comparator.reversed())
        val loaded = if (after == null) ordered else ordered.dropWhile { row ->
            val position = compareValuesBy(ActivityCursor(row.startsAt, row.id), after, ActivityCursor::startsAt, ActivityCursor::id)
            if (order == ActivityOrder.ASCENDING) position <= 0 else position >= 0
        }
        val page = loaded.take(DEMO_PAGE_SIZE)
        val next = if (loaded.size > DEMO_PAGE_SIZE) page.last().let { ActivityCursor(it.startsAt, it.id) } else null
        return ActivityPage(page.searchActivityPage(filter.search), next)
    }

    override suspend fun getActivity(activityId: String): PromoActivity? =
        DemoData.publishedActivities.firstOrNull { it.id == activityId }

    override suspend fun createActivity(details: ActivityDetails, targetSchoolId: String?): PromoActivity =
        unsupportedDemoOperation()

    override suspend fun updateActivity(activityId: String, details: ActivityDetails, expectedUpdatedAt: Instant?): Unit =
        unsupportedDemoOperation()

    override suspend fun cancelActivity(activityId: String, expectedUpdatedAt: Instant?): Unit = unsupportedDemoOperation()
    override suspend fun removeActivity(activityId: String, expectedUpdatedAt: Instant?): Unit = unsupportedDemoOperation()
}
