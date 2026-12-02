package rs.astasad.app.data.repository.firebase

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import java.time.DateTimeException
import java.time.Instant
import java.util.Base64
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import rs.astasad.app.BuildConfig
import rs.astasad.app.data.model.Enrollment
import rs.astasad.app.data.model.EnrollmentStatus
import rs.astasad.app.data.repository.EnrollmentCursor
import rs.astasad.app.data.repository.EnrollmentPage
import rs.astasad.app.data.repository.EnrollmentFailure
import rs.astasad.app.data.repository.EnrollmentFailure.Reason
import rs.astasad.app.data.repository.EnrollmentRepository
import rs.astasad.app.data.repository.ParticipantIdentity
import rs.astasad.app.data.repository.RosterPage
import rs.astasad.app.data.repository.RosterParticipant

internal class FirebaseEnrollmentRepository(
    context: Context,
    private val expectedUid: String
) : EnrollmentRepository {
    private val applicationContext = context.applicationContext

    override val isAvailable get() = BuildConfig.CATALOG_DELETE_ORIGIN.isNotEmpty()

    override suspend fun getOwnEnrollment(activityId: String): Enrollment? = readOwn(session(), activityId)

    override suspend fun listOwnEnrollmentPage(after: EnrollmentCursor?): EnrollmentPage {
        val session = session()
        val request = JSONObject()
        if (after != null) request.put("after", after.toWireCursor())
        val result = call(session, "listOwnEnrollments", request)
        val rows = result.optJSONArray("enrollments") ?: throw EnrollmentFailure(Reason.INVALID_DATA)
        val items = List(rows.length()) { index ->
            val row = rows.optJSONObject(index) ?: throw EnrollmentFailure(Reason.INVALID_DATA)
            row.toEnrollment(session.uid, row.optString("activityId"))
        }
        val hasMore = result.opt("hasMore") as? Boolean ?: throw EnrollmentFailure(Reason.INVALID_DATA)
        val next = if (hasMore) {
            val last = items.lastOrNull() ?: throw EnrollmentFailure(Reason.INVALID_DATA)
            EnrollmentCursor(last.id, last.updatedAt)
        } else null
        return EnrollmentPage(items, next)
    }

    override suspend fun applyToActivity(activityId: String): Enrollment {
        val session = session()
        mutate(session, "enrollInActivity", activityId, EnrollmentStatus.ACTIVE, activityRequest(activityId))
        return try {
            readOwn(session, activityId)?.takeIf { it.status == EnrollmentStatus.ACTIVE }
                ?: throw EnrollmentFailure(Reason.OUTCOME_UNKNOWN)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw EnrollmentFailure(Reason.OUTCOME_UNKNOWN)
        }
    }

    override suspend fun cancelOwnEnrollment(activityId: String, reason: String, revision: Instant) {
        mutate(session(), "cancelEnrollment", activityId, EnrollmentStatus.CANCELLED,
            activityRequest(activityId).put("reason", reason).put("revision", revision.toWireTimestamp()))
    }

    override suspend fun completeOwnEnrollment(activityId: String, note: String?, revision: Instant) {
        mutate(session(), "completeEnrollment", activityId, EnrollmentStatus.COMPLETED,
            activityRequest(activityId).put("note", note ?: JSONObject.NULL).put("revision", revision.toWireTimestamp()))
    }

    override suspend fun listParticipantPage(activityId: String, after: EnrollmentCursor?): RosterPage {
        val request = activityRequest(activityId)
        if (after != null) request.put("after", after.toWireCursor())
        val result = call(session(), "listActivityParticipants", request)
        val rows = result.optJSONArray("participants") ?: throw EnrollmentFailure(Reason.INVALID_DATA)
        val items = List(rows.length()) { index ->
            val row = rows.optJSONObject(index) ?: throw EnrollmentFailure(Reason.INVALID_DATA)
            row.toRosterParticipant(activityId)
        }
        val hasMore = result.opt("hasMore") as? Boolean ?: throw EnrollmentFailure(Reason.INVALID_DATA)
        val next = if (hasMore) {
            val last = items.lastOrNull()?.enrollment ?: throw EnrollmentFailure(Reason.INVALID_DATA)
            EnrollmentCursor(last.id, last.updatedAt)
        } else null
        return RosterPage(items, next)
    }

    override suspend fun getParticipant(activityId: String, studentId: String): RosterParticipant? =
        readParticipant(session(), activityId, studentId)

    private suspend fun readParticipant(session: Session, activityId: String, studentId: String): RosterParticipant? {
        val result = call(session, "getActivityParticipant", participantRequest(activityId, studentId))
        if (result.has("participant") && result.isNull("participant")) return null
        val row = result.optJSONObject("participant") ?: throw EnrollmentFailure(Reason.INVALID_DATA)
        return row.toRosterParticipant(activityId, studentId)
    }

    override suspend fun lookupParticipant(activityId: String, email: String): ParticipantIdentity? {
        val result = call(session(), "lookupActivityParticipant", activityRequest(activityId).put("email", email))
        if (result.has("participant") && result.isNull("participant")) return null
        val participant = result.optJSONObject("participant") ?: throw EnrollmentFailure(Reason.INVALID_DATA)
        val id = (participant.opt("studentId") as? String)?.takeIf(::validCatalogId)
            ?: throw EnrollmentFailure(Reason.INVALID_DATA)
        val name = (participant.opt("displayName") as? String)?.takeIf { it.isNotBlank() }
            ?: throw EnrollmentFailure(Reason.INVALID_DATA)
        return ParticipantIdentity(id, name)
    }

    override suspend fun addParticipant(activityId: String, studentId: String): Enrollment {
        val session = session()
        mutate(
            session, "addActivityParticipant", activityId, EnrollmentStatus.ACTIVE,
            participantRequest(activityId, studentId), studentId
        )
        return try {
            readParticipant(session, activityId, studentId)?.enrollment?.takeIf { it.status == EnrollmentStatus.ACTIVE }
                ?: throw EnrollmentFailure(Reason.OUTCOME_UNKNOWN)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw EnrollmentFailure(Reason.OUTCOME_UNKNOWN)
        }
    }

    override suspend fun removeParticipant(activityId: String, studentId: String, revision: Instant) {
        mutate(
            session(), "removeActivityParticipant", activityId, EnrollmentStatus.CANCELLED,
            participantRequest(activityId, studentId).put("revision", revision.toWireTimestamp()), studentId
        )
    }

    private fun participantRequest(activityId: String, studentId: String): JSONObject {
        if (!validCatalogId(studentId)) throw EnrollmentFailure(Reason.INVALID_INPUT)
        return activityRequest(activityId).put("studentId", studentId)
    }

    private suspend fun readOwn(session: Session, activityId: String): Enrollment? {
        val result = call(session, "getOwnEnrollment", activityRequest(activityId))
        if (result.has("enrollment") && result.isNull("enrollment")) return null
        val row = result.optJSONObject("enrollment") ?: throw EnrollmentFailure(Reason.INVALID_DATA)
        return row.toEnrollment(session.uid, activityId)
    }

    private suspend fun mutate(
        session: Session, function: String, id: String, status: EnrollmentStatus, data: JSONObject, studentId: String = session.uid
    ) {
        val result = call(session, function, data, mutating = true)
        if (result.optString("activityId") != id || result.optString("enrollmentId") != canonicalEnrollmentId(id, studentId) ||
            result.optString("status") != status.name || result.opt("changed") !is Boolean
        ) throw EnrollmentFailure(Reason.OUTCOME_UNKNOWN)
    }

    private fun activityRequest(id: String): JSONObject {
        if (!validCatalogId(id)) throw EnrollmentFailure(Reason.INVALID_INPUT)
        return JSONObject().put("activityId", id)
    }

    private fun session(): Session {
        if (!isAvailable) throw EnrollmentFailure(Reason.UNAVAILABLE)
        val app = FirebaseApp.initializeApp(applicationContext) ?: throw EnrollmentFailure(Reason.UNAVAILABLE)
        val uid = FirebaseAuth.getInstance(app).currentUser?.uid ?: throw EnrollmentFailure(Reason.ACCESS)
        if (uid != expectedUid) throw EnrollmentFailure(Reason.ACCESS)
        return Session(app, uid)
    }

    private suspend fun call(session: Session, function: String, data: JSONObject, mutating: Boolean = false): JSONObject =
        try {
            callLocalFunction(session.app, function, data, expectedUid = session.uid)
        } catch (failure: LocalCallableFailure) {
            throw EnrollmentFailure(enrollmentFailureReason(failure.status, failure.details, failure.httpStatus, mutating))
        }

    private data class Session(val app: FirebaseApp, val uid: String)
}

private fun JSONObject.toRosterParticipant(activityId: String, expectedStudentId: String? = null): RosterParticipant {
    val row = optJSONObject("enrollment") ?: throw EnrollmentFailure(Reason.INVALID_DATA)
    val uid = (row.opt("studentId") as? String)?.takeIf(::validCatalogId) ?: throw EnrollmentFailure(Reason.INVALID_DATA)
    if (expectedStudentId != null && uid != expectedStudentId) throw EnrollmentFailure(Reason.INVALID_DATA)
    val name = when (val value = opt("displayName")) {
        null, JSONObject.NULL -> null
        is String -> value
        else -> throw EnrollmentFailure(Reason.INVALID_DATA)
    }
    return RosterParticipant(row.toEnrollment(uid, activityId), name)
}

private fun EnrollmentCursor.toWireCursor() =
    JSONObject().put("id", id).put("updatedAt", updatedAt.toWireTimestamp())

private fun JSONObject.toEnrollment(uid: String, activityId: String): Enrollment {
    fun invalid(): Nothing = throw EnrollmentFailure(Reason.INVALID_DATA)
    val id = opt("id") as? String ?: invalid()
    if (!validCatalogId(activityId) || opt("activityId") != activityId || opt("studentId") != uid ||
        id != canonicalEnrollmentId(activityId, uid)
    ) invalid()
    val status = EnrollmentStatus.entries.firstOrNull { it.name == opt("status") } ?: invalid()
    val created = optJSONObject("createdAt")?.wireTimestamp() ?: invalid()
    val updated = optJSONObject("updatedAt")?.wireTimestamp() ?: invalid()
    if (updated < created) invalid()
    fun note(key: String): String? = when (val value = opt(key)) {
        null, JSONObject.NULL -> null
        is String -> value
        else -> invalid()
    }
    return Enrollment(id, activityId, uid, status, created, updated, note("cancellationReason"), note("completionNote"))
}

private fun JSONObject.wireTimestamp(): Instant? {
    val seconds = opt("seconds").exactInteger() ?: return null
    val nanos = opt("nanoseconds").exactInteger()?.takeIf { it in 0L..999_999_999L } ?: return null
    return try {
        Instant.ofEpochSecond(seconds, nanos)
    } catch (_: DateTimeException) {
        null
    }
}

private fun Any?.exactInteger(): Long? = when (this) {
    is Int -> toLong()
    is Long -> this
    else -> null
}

private fun Instant.toWireTimestamp() = JSONObject().put("seconds", epochSecond).put("nanoseconds", nano)

private fun canonicalEnrollmentId(activityId: String, uid: String): String {
    val encoder = Base64.getUrlEncoder().withoutPadding()
    return "v1.${encoder.encodeToString(activityId.toByteArray())}.${encoder.encodeToString(uid.toByteArray())}"
}

internal fun enrollmentFailureReason(status: String, detail: String?, http: Int, mutation: Boolean): Reason = when (detail) {
    "ALREADY_ENROLLED" -> Reason.ALREADY_ENROLLED
    "ACTIVITY_FULL" -> Reason.FULL
    "INELIGIBLE_PARTICIPANT" -> Reason.INELIGIBLE_PARTICIPANT
    "ACTIVITY_UNPUBLISHED", "ACTIVITY_STARTED", "ENROLLMENT_CLOSED" -> Reason.CLOSED
    "ACTIVITY_ONGOING" -> Reason.NOT_ENDED
    "STALE_ENROLLMENT", "TRANSACTION_CONFLICT" -> Reason.CONFLICT
    "INVALID_ACTIVITY", "INVALID_ENROLLMENT" -> Reason.INVALID_DATA
    else -> when (status) {
        "NO_ORIGIN", "NO_PROJECT", "FAILED_PRECONDITION" -> Reason.UNAVAILABLE
        "UNAUTHENTICATED", "PERMISSION_DENIED" -> Reason.ACCESS
        "NOT_FOUND" -> Reason.MISSING
        "INVALID_ARGUMENT" -> Reason.INVALID_INPUT
        "ALREADY_EXISTS" -> Reason.ALREADY_ENROLLED
        "ABORTED" -> Reason.CONFLICT
        "UNAVAILABLE", "DEADLINE_EXCEEDED", "INTERNAL", "UNKNOWN" ->
            if (mutation) Reason.OUTCOME_UNKNOWN else Reason.NETWORK
        else -> when {
            http == 401 || http == 403 -> Reason.ACCESS
            http == 404 -> Reason.UNAVAILABLE
            mutation -> Reason.OUTCOME_UNKNOWN
            http >= 500 || http == 429 -> Reason.NETWORK
            else -> Reason.UNEXPECTED
        }
    }
}
