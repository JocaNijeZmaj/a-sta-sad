package rs.astasad.app.data.repository.firebase

import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.ActivityTimeSlot
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.canCreateActivity
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.repository.ActivityCursor
import rs.astasad.app.data.repository.ActivityDetails
import rs.astasad.app.data.repository.ActivityFailure
import rs.astasad.app.data.repository.ActivityFailure.Reason
import rs.astasad.app.data.repository.ActivityFilter
import rs.astasad.app.data.repository.ActivityOrder
import rs.astasad.app.data.repository.ActivityPage
import rs.astasad.app.data.repository.ActivityRepository
import rs.astasad.app.data.repository.ProfileObservation
import rs.astasad.app.data.repository.searchActivityPage

class FirebaseActivityRepository(context: Context) : ActivityRepository {
    private val applicationContext = context.applicationContext

    private val app get() = FirebaseApp.initializeApp(applicationContext)
        ?: throw ActivityFailure(Reason.CONFIGURATION_UNAVAILABLE)
    private val db get() = FirebaseFirestore.getInstance(app)
    private val activities get() = db.collection("activities")

    override suspend fun listActivities(filter: ActivityFilter): List<PromoActivity> =
        listActivityPage(filter).activities

    override suspend fun listActivityPage(filter: ActivityFilter, order: ActivityOrder, after: ActivityCursor?): ActivityPage {
        val constraints = filter.activityQuery()
        after?.let { requireActivityId(it.id) }
        val direction = when (order) {
            ActivityOrder.ASCENDING -> Query.Direction.ASCENDING
            ActivityOrder.DESCENDING -> Query.Direction.DESCENDING
        }
        return activityOperation {
            val ordered = activities.query(constraints).orderBy("startsAt", direction)
                .orderBy(FieldPath.documentId(), direction)
            val window = if (after == null) ordered else ordered.startAfter(after.startsAt.firestoreActivityTime(), after.id)
            val documents = window.limit(PAGE_SIZE + 1L).get(Source.SERVER).await().documents
            val page = documents.take(PAGE_SIZE).map { it.toPromoActivity() }
            val next = if (documents.size > PAGE_SIZE) page.last().let { ActivityCursor(it.startsAt, it.id) } else null
            ActivityPage(page.searchActivityPage(filter.search), next)
        }
    }

    override suspend fun getActivity(activityId: String): PromoActivity? {
        requireActivityId(activityId)
        return activityOperation(activityId) {
            val snapshot = activities.document(activityId).get(Source.SERVER).await()
            if (snapshot.exists()) snapshot.toPromoActivity() else null
        }
    }

    override suspend fun createActivity(details: ActivityDetails, targetSchoolId: String?): PromoActivity {
        val fields = details.activityFields()
        targetSchoolId?.let(::requireActivityId)
        val uid = FirebaseAuth.getInstance(app).currentUser?.uid ?: throw ActivityFailure(Reason.UNAUTHENTICATED)
        val schoolId = resolveSchool(uid, targetSchoolId)
        val document = activities.document()
        activityOperation(document.id) {
            document.set(activityCreateFields(fields, schoolId, uid)).await()
        }
        val created = try {
            getActivity(document.id)
        } catch (_: ActivityFailure) {
            null
        }
        return created ?: throw ActivityFailure(Reason.CREATED_RESULT_UNAVAILABLE, document.id)
    }

    override suspend fun updateActivity(activityId: String, details: ActivityDetails, expectedUpdatedAt: Instant?) {
        val fields = details.activityFields()
        update(activityId, expectedUpdatedAt) { current ->
            if (current.timeSlots.isNotEmpty() &&
                (details.startsAt != current.startsAt || details.endsAt != current.endsAt)
            ) throw ActivityFailure(Reason.INVALID_SCHEDULE, activityId)
            val patch = if (current.timeSlots.isEmpty()) fields else fields - setOf("startsAt", "endsAt")
            current.activityEdits(patch, details.capacity)
        }
    }

    override suspend fun updateActivitySchedule(
        activityId: String, slots: List<ActivityTimeSlot>, expectedUpdatedAt: Instant
    ) {
        requireActivityId(activityId)
        fun Instant.asJson() = JSONObject().put("seconds", epochSecond).put("nanoseconds", nano)
        val schedule = JSONArray()
        slots.forEach { slot ->
            schedule.put(JSONObject().put("id", slot.id)
                .put("startsAt", slot.startsAt.asJson()).put("endsAt", slot.endsAt.asJson()))
        }
        val data = JSONObject().put("activityId", activityId)
            .put("revision", expectedUpdatedAt.asJson()).put("slots", schedule)
        try {
            val result = callLocalFunction(app, "updateActivitySchedule", data)
            if (!result.optBoolean("saved")) throw ActivityFailure(Reason.UNAVAILABLE, activityId)
        } catch (failure: LocalCallableFailure) {
            val reason = when (failure.details) {
                "STALE_ACTIVITY" -> Reason.STALE_ACTIVITY
                "ACTIVITY_REMOVED" -> Reason.INVALID_STATUS_TRANSITION
                "SLOT_OVERLAP" -> Reason.OVERLAPPING_SLOTS
                else -> when (failure.status) {
                    "NO_ORIGIN", "NO_PROJECT" -> Reason.CONFIGURATION_UNAVAILABLE
                    "INVALID_ARGUMENT" -> Reason.INVALID_SCHEDULE
                    else -> activityFailureReason(failure.status).let {
                        if (it == Reason.UNEXPECTED) Reason.UNAVAILABLE else it
                    }
                }
            }
            throw ActivityFailure(reason, activityId)
        }
    }

    override suspend fun cancelActivity(activityId: String, expectedUpdatedAt: Instant?) =
        update(activityId, expectedUpdatedAt) { activityStatusChange(it, ActivityStatus.CANCELLED) }

    override suspend fun removeActivity(activityId: String, expectedUpdatedAt: Instant?) =
        update(activityId, expectedUpdatedAt) { activityStatusChange(it, ActivityStatus.REMOVED) }

    private suspend fun resolveSchool(uid: String, targetSchoolId: String?): String = activityOperation {
        val snapshot = db.collection("users").document(uid).get(Source.SERVER).await()
        activitySchool(snapshot.verifiedActivityProfile(uid), targetSchoolId)
    }

    private suspend fun update(
        activityId: String,
        expectedUpdatedAt: Instant?,
        changes: (PromoActivity) -> Map<String, Any>
    ) {
        requireActivityId(activityId)
        val uid = FirebaseAuth.getInstance(app).currentUser?.uid ?: throw ActivityFailure(Reason.UNAUTHENTICATED)
        val document = activities.document(activityId)
        val profile = document.firestore.collection("users").document(uid)
        val found = activityOperation(activityId) {
            document.firestore.runTransaction { transaction ->
                val manager = transaction.get(profile).verifiedActivityProfile(uid)
                if (!manager.canCreateActivity()) throw ActivityFailure(Reason.PERMISSION_DENIED)
                val snapshot = transaction.get(document)
                if (!snapshot.exists()) return@runTransaction false
                val current = snapshot.toPromoActivity()
                current.requireActivityMutation(manager, expectedUpdatedAt)
                val patch = changes(current)
                if (patch.any { (field, value) -> snapshot.get(field) != value }) {
                    transaction.update(document, patch + ("updatedAt" to FieldValue.serverTimestamp()))
                }
                true
            }.await()
        }
        if (!found) throw ActivityFailure(Reason.NOT_FOUND, activityId)
    }

    private companion object {
        const val PAGE_SIZE = 25
    }
}

private fun Query.query(constraints: ActivityQuery): Query {
    var filtered = whereEqualTo("status", constraints.status.name)
    constraints.schoolId?.let { filtered = filtered.whereEqualTo("schoolId", it) }
    constraints.type?.let { filtered = filtered.whereEqualTo("type", it.name) }
    constraints.startsFrom?.let { filtered = filtered.whereGreaterThanOrEqualTo("startsAt", it) }
    constraints.startsBefore?.let { filtered = filtered.whereLessThan("startsAt", it) }
    return filtered
}

private fun DocumentSnapshot.verifiedActivityProfile(uid: String): UserProfile {
    if (metadata.hasPendingWrites()) throw ActivityFailure(Reason.PERMISSION_DENIED)
    return when (val decoded = decodeSessionProfile(uid, data)) {
        is ProfileObservation.Verified -> decoded.profile
        ProfileObservation.Invalid -> throw ActivityFailure(Reason.MALFORMED_DOCUMENT, uid)
        else -> throw ActivityFailure(Reason.PERMISSION_DENIED)
    }
}

private fun DocumentSnapshot.toPromoActivity(): PromoActivity =
    decodeActivity(id, data ?: throw ActivityFailure(Reason.MALFORMED_DOCUMENT, id))

private suspend fun <T> activityOperation(id: String? = null, operation: suspend () -> T): T =
    try {
        operation()
    } catch (failure: FirebaseFirestoreException) {
        // Client transaction callbacks can wrap application failures in an SDK exception.
        (failure.cause as? ActivityFailure)?.let { throw it }
        throw ActivityFailure(activityFailureReason(failure.code.name), id)
    }

internal fun activityFailureReason(code: String): Reason = when (code) {
    "PERMISSION_DENIED" -> Reason.PERMISSION_DENIED
    "UNAUTHENTICATED" -> Reason.UNAUTHENTICATED
    "NOT_FOUND" -> Reason.NOT_FOUND
    "INVALID_ARGUMENT" -> Reason.INVALID_INPUT
    "ABORTED", "DEADLINE_EXCEEDED", "RESOURCE_EXHAUSTED", "UNAVAILABLE" -> Reason.UNAVAILABLE
    else -> Reason.UNEXPECTED
}
