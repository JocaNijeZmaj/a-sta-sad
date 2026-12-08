package rs.astasad.app.data.repository.firebase

import com.google.firebase.Timestamp
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.model.scheduledTerms
import rs.astasad.app.data.repository.ActivityDetails
import rs.astasad.app.data.repository.ActivityFailure
import rs.astasad.app.data.repository.ActivityFailure.Reason
import rs.astasad.app.data.repository.ActivityFilter
import rs.astasad.app.data.repository.searchActivityPage

class ActivityDocumentsTest {
    private val start = Instant.parse("2026-11-03T09:00:00Z")
    private val details = ActivityDetails(
        "Od ideje do prototipa", "Test radionica", ActivityType.WORKSHOP, start,
        start.plusSeconds(7200), "Test sala", 4, 0
    )
    private val fields = details.activityFields() + mapOf(
        "schoolId" to "fb05-school-01", "authorId" to "fb05-professor-01", "status" to "PUBLISHED",
        "reservedSeatCount" to 4L, "createdAt" to Timestamp(100, 0), "updatedAt" to Timestamp(101, 0)
    )

    @Test
    fun seededShapeMapsAuditAndMoneyWithoutFloatingPointCoercion() {
        val activity = decodeActivity("fb05-activity-01", fields + ("cost" to Long.MAX_VALUE))
        assertEquals("fb05-activity-01", activity.id)
        assertEquals("fb05-school-01", activity.schoolId)
        assertEquals("fb05-professor-01", activity.authorId)
        assertEquals(ActivityStatus.PUBLISHED, activity.status)
        assertEquals(ActivityType.WORKSHOP, activity.type)
        assertEquals(start, activity.startsAt)
        assertEquals(start.plusSeconds(7200), activity.endsAt)
        assertEquals(Instant.ofEpochSecond(101), activity.updatedAt)
        assertEquals(Long.MAX_VALUE, activity.costMinorUnits)
        assertEquals(4, activity.reservedSeatCount)
        assertNull(activity.visitCount)
        assertEquals(3, decodeActivity("id", fields + ("visitCount" to 3L)).visitCount)
    }

    @Test
    fun mapsLegacyAndExplicitTermsAndRejectsContradictoryBounds() {
        val legacy = decodeActivity("legacy", fields)
        assertTrue(legacy.timeSlots.isEmpty())
        assertEquals(listOf("legacy"), legacy.scheduledTerms().map { it.id })
        val first = mapOf("id" to "first", "startsAt" to fields.getValue("startsAt"),
            "endsAt" to start.plusSeconds(1800).firestoreActivityTime())
        val second = mapOf("id" to "second", "startsAt" to start.plusSeconds(3600).firestoreActivityTime(),
            "endsAt" to fields.getValue("endsAt"))
        val explicit = decodeActivity("explicit", fields + ("timeSlots" to listOf(first, second)))
        assertEquals(listOf("first", "second"), explicit.scheduledTerms().map { it.id })
        assertEquals(legacy.reservedSeatCount, explicit.reservedSeatCount)
        for (bad in listOf(emptyList(), listOf(first), listOf(second, first),
            listOf(first, second + ("id" to "first")), listOf(first, second + ("startsAt" to first.getValue("startsAt"))))) {
            assertFailure(Reason.MALFORMED_DOCUMENT) { decodeActivity("invalid", fields + ("timeSlots" to bad)) }
        }
    }

    @Test
    fun malformedRequiredFieldsEnumsAndInvalidInvariantsAreTyped() {
        val malformed = listOf(
            fields - "startsAt", fields - "reservedSeatCount", fields + ("cost" to 0.5),
            fields + ("cost" to -1L), fields + ("capacity" to 0L), fields + ("reservedSeatCount" to 5L),
            fields + ("capacity" to Int.MAX_VALUE.toLong() + 1L), fields + ("visitCount" to -1L),
            fields + ("type" to "UNKNOWN"), fields + ("status" to "UNKNOWN"),
            fields + ("schoolId" to "invalid/path"), fields + ("updatedAt" to Timestamp(99, 0)),
            fields + ("endsAt" to fields.getValue("startsAt"))
        )
        for (data in malformed) {
            val failure = assertThrows(ActivityFailure::class.java) { decodeActivity("broken", data) }
            assertEquals(Reason.MALFORMED_DOCUMENT, failure.reason)
            assertEquals("broken", failure.documentId)
        }
    }

    @Test
    fun validatesWritesAtFirestoreTimestampPrecision() {
        val invalid = listOf(
            details.copy(title = " "), details.copy(location = ""), details.copy(description = ""),
            details.copy(capacity = 0), details.copy(costMinorUnits = -1),
            details.copy(endsAt = start), details.copy(endsAt = start.plusNanos(999)),
            details.copy(endsAt = Instant.MAX)
        )
        for (candidate in invalid) assertFailure(Reason.INVALID_INPUT) { candidate.activityFields() }
        assertEquals(Timestamp(start.epochSecond, 1_000), details.copy(startsAt = start.plusNanos(1234)).activityFields()["startsAt"])
    }

    @Test
    fun editsPreserveProtectedFieldsAndCannotReduceCapacityBelowReservations() {
        val current = decodeActivity("activity", fields)
        val editable = details.activityFields()
        assertEquals(setOf("title", "description", "type", "startsAt", "endsAt", "location", "capacity", "cost"), editable.keys)
        val created = activityCreateFields(editable, "school", "author")
        assertEquals(0L, created["reservedSeatCount"])
        assertEquals("PUBLISHED", created["status"])
        assertEquals("author", created["authorId"])
        assertEquals("school", created["schoolId"])
        assertTrue("createdAt" in created && "updatedAt" in created && "visitCount" !in created)
        assertEquals(editable, current.activityEdits(editable, details.capacity))
        assertFailure(Reason.CAPACITY_BELOW_RESERVATIONS) {
            current.activityEdits(details.copy(capacity = 3).activityFields(), 3)
        }
    }

    @Test
    fun cancellationAndSoftRemovalRespectTheStateMachine() {
        val published = decodeActivity("activity", fields)
        val cancelled = published.copy(status = ActivityStatus.CANCELLED)
        val removed = published.copy(status = ActivityStatus.REMOVED)
        assertEquals(mapOf("status" to "CANCELLED"), activityStatusChange(published, ActivityStatus.CANCELLED))
        assertEquals(mapOf("status" to "REMOVED"), activityStatusChange(cancelled, ActivityStatus.REMOVED))
        assertTrue(activityStatusChange(removed, ActivityStatus.REMOVED).isEmpty())
        assertFailure(Reason.INVALID_STATUS_TRANSITION) { activityStatusChange(removed, ActivityStatus.CANCELLED) }
        assertFailure(Reason.INVALID_STATUS_TRANSITION) {
            removed.activityEdits(details.activityFields(), 4)
        }
    }

    @Test
    fun queriesUsePublishedDefaultExactFiltersAndLocalPageSearch() {
        assertEquals(ActivityStatus.PUBLISHED, ActivityFilter().activityQuery().status)
        val filter = ActivityFilter(
            schoolId = "school", type = ActivityType.WORKSHOP, status = ActivityStatus.CANCELLED,
            startsFrom = start.plusNanos(1), startsBefore = start.plusSeconds(60)
        )
        val plan = filter.activityQuery()
        assertEquals("school", plan.schoolId)
        assertEquals(ActivityType.WORKSHOP, plan.type)
        assertEquals(ActivityStatus.CANCELLED, plan.status)
        assertEquals(Timestamp(start.epochSecond, 1_000), plan.startsFrom)
        assertEquals(Timestamp(start.epochSecond + 60, 0), plan.startsBefore)
        assertFailure(Reason.INVALID_INPUT) { filter.copy(startsBefore = start).activityQuery() }
        assertFailure(Reason.INVALID_INPUT) { ActivityFilter(startsFrom = Instant.MAX).activityQuery() }

        val loaded = listOf(decodeActivity("activity", fields))
        assertEquals(loaded, loaded.searchActivityPage("  PROTOTIPA "))
        assertEquals(loaded, loaded.searchActivityPage("RADIONICA"))
        assertTrue(loaded.searchActivityPage("sajam").isEmpty())
    }

    @Test
    fun createUsesTrustedProfileAssignmentAndMapsBackendFailures() {
        val professor = UserProfile("uid", "Professor", "p@example.invalid", UserRole.PROFESSOR, AccountStatus.ACTIVE, start, "school")
        assertEquals("school", activitySchool(professor, null))
        assertFailure(Reason.PERMISSION_DENIED) { activitySchool(professor, "other") }
        assertFailure(Reason.PERMISSION_DENIED) { activitySchool(professor.copy(status = AccountStatus.BANNED), null) }
        assertFailure(Reason.PERMISSION_DENIED) { activitySchool(professor.copy(role = UserRole.STUDENT), "school") }
        assertEquals("other", activitySchool(professor.copy(role = UserRole.ADMIN), "other"))
        assertEquals(Reason.PERMISSION_DENIED, activityFailureReason("PERMISSION_DENIED"))
        assertEquals(Reason.UNAVAILABLE, activityFailureReason("UNAVAILABLE"))
        assertEquals(Reason.NOT_FOUND, activityFailureReason("NOT_FOUND"))
    }

    private fun assertFailure(reason: Reason, operation: () -> Unit) {
        assertEquals(reason, assertThrows(ActivityFailure::class.java) { operation() }.reason)
    }
}
