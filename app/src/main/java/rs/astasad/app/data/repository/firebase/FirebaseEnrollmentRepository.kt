package rs.astasad.app.data.repository.firebase

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Query.Direction.DESCENDING
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import java.time.Instant
import java.util.Base64
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.Enrollment
import rs.astasad.app.data.model.EnrollmentStatus
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.canManageActivity
import rs.astasad.app.data.model.canManageOwnEnrollments
import rs.astasad.app.data.repository.ActivityFailure
import rs.astasad.app.data.repository.EnrollmentCursor
import rs.astasad.app.data.repository.EnrollmentPage
import rs.astasad.app.data.repository.EnrollmentFailure
import rs.astasad.app.data.repository.EnrollmentFailure.Reason
import rs.astasad.app.data.repository.EnrollmentRepository
import rs.astasad.app.data.repository.ParticipantIdentity
import rs.astasad.app.data.repository.ProfileObservation
import rs.astasad.app.data.repository.RosterPage
import rs.astasad.app.data.repository.RosterParticipant
import rs.astasad.app.data.repository.RosterInvitation
import rs.astasad.app.data.repository.validRosterCode

internal class FirebaseEnrollmentRepository(
    context: Context,
    private val expectedUid: String
) : EnrollmentRepository {
    private val applicationContext = context.applicationContext

    override val isAvailable get() = configuredFirebaseApp(applicationContext) != null

    override suspend fun getOwnEnrollment(activityId: String): Enrollment? = readOwn(session(), activityId)

    override suspend fun listOwnEnrollmentPage(after: EnrollmentCursor?): EnrollmentPage {
        val session = session()
        return enrollmentRead {
            val documents = session.ownEnrollments().enrollmentPage(after).get(Source.SERVER).await().documents
            val items = documents.take(PAGE_SIZE).map { decodeEnrollmentDocument(it.id, it.data, session.uid) }
            val next = if (documents.size > PAGE_SIZE) items.last().let { EnrollmentCursor(it.id, it.updatedAt) } else null
            EnrollmentPage(items, next)
        }
    }

    override suspend fun applyToActivity(activityId: String): Enrollment {
        val session = session()
        reserveSeat(session, activityId)
        return try {
            readOwn(session, activityId)?.takeIf { it.status == EnrollmentStatus.ACTIVE }
                ?: throw EnrollmentFailure(Reason.OUTCOME_UNKNOWN)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw EnrollmentFailure(Reason.OUTCOME_UNKNOWN)
        }
    }

    private suspend fun reserveSeat(session: Session, activityId: String) {
        if (!validCatalogId(activityId)) throw EnrollmentFailure(Reason.INVALID_INPUT)
        val id = canonicalEnrollmentId(activityId, session.uid)
        if (!validCatalogId(id)) throw EnrollmentFailure(Reason.INVALID_INPUT)
        val db = FirebaseFirestore.getInstance(session.app)
        val activityRef = db.collection("activities").document(activityId)
        val enrollmentRef = db.collection("enrollments").document(id)

        try {
            db.runTransaction { transaction ->
                val profile = transaction.requireEligibleProfile(db, session.uid)

                val activityFields = transaction.get(activityRef).data ?: throw EnrollmentFailure(Reason.MISSING)
                val activity = try {
                    decodeActivity(activityId, activityFields)
                } catch (_: ActivityFailure) {
                    throw EnrollmentFailure(Reason.INVALID_DATA)
                }
                val seats = activity.reservedSeatCount ?: throw EnrollmentFailure(Reason.INVALID_DATA)
                val existing = transaction.get(enrollmentRef).data?.let {
                    decodeEnrollmentDocument(id, it, session.uid, activityId)
                }
                when (existing?.status) {
                    EnrollmentStatus.ACTIVE -> throw EnrollmentFailure(Reason.ALREADY_ENROLLED)
                    EnrollmentStatus.COMPLETED -> throw EnrollmentFailure(Reason.CLOSED)
                    EnrollmentStatus.CANCELLED, null -> Unit
                }
                if (activity.status != ActivityStatus.PUBLISHED || Instant.now() >= activity.startsAt) {
                    throw EnrollmentFailure(Reason.CLOSED)
                }
                if (seats >= activity.capacity) throw EnrollmentFailure(Reason.FULL)

                val timestamp = FieldValue.serverTimestamp()
                if (existing == null) {
                    transaction.set(enrollmentRef, mapOf(
                        "activityId" to activityId, "studentId" to session.uid, "status" to EnrollmentStatus.ACTIVE.name,
                        "createdAt" to timestamp, "updatedAt" to timestamp,
                        "participantDisplayName" to profile.displayName
                    ))
                } else {
                    transaction.update(enrollmentRef, mapOf(
                        "status" to EnrollmentStatus.ACTIVE.name, "updatedAt" to timestamp,
                        "cancellationReason" to FieldValue.delete(), "completionNote" to FieldValue.delete(),
                        "cancelledFromUpdatedAt" to FieldValue.delete(),
                        "participantDisplayName" to profile.displayName
                    ))
                }
                transaction.update(activityRef, mapOf("reservedSeatCount" to seats.toLong() + 1, "updatedAt" to timestamp))
                Unit
            }.await()
        } catch (failure: FirebaseFirestoreException) {
            throw (failure.cause as? EnrollmentFailure ?: EnrollmentFailure(enrollmentTransactionFailureReason(failure.code.name)))
        }
    }

    override suspend fun cancelOwnEnrollment(activityId: String, reason: String, revision: Instant) {
        val session = session()
        val note = reason.trim()
        val id = canonicalEnrollmentId(activityId, session.uid)
        if (!validCatalogId(activityId) || !validCatalogId(id) || note.isEmpty() || note.length > 1000) {
            throw EnrollmentFailure(Reason.INVALID_INPUT)
        }
        val expected = try {
            Timestamp(revision.epochSecond, revision.nano)
        } catch (_: IllegalArgumentException) {
            throw EnrollmentFailure(Reason.INVALID_INPUT)
        }
        val db = FirebaseFirestore.getInstance(session.app)
        val activityRef = db.collection("activities").document(activityId)
        val enrollmentRef = db.collection("enrollments").document(id)
        try {
            db.runTransaction { transaction ->
                transaction.requireEligibleProfile(db, session.uid)
                val snapshot = transaction.get(enrollmentRef)
                if (!snapshot.exists()) throw EnrollmentFailure(Reason.MISSING)
                val enrollment = decodeEnrollmentDocument(id, snapshot.data, session.uid, activityId)
                if (enrollment.status == EnrollmentStatus.CANCELLED) return@runTransaction Unit
                if (enrollment.status != EnrollmentStatus.ACTIVE) throw EnrollmentFailure(Reason.CLOSED)
                if (enrollment.updatedAt != revision) throw EnrollmentFailure(Reason.CONFLICT)

                try {
                    val activity = transaction.get(activityRef)
                    if (!activity.exists()) throw EnrollmentFailure(Reason.MISSING)
                    val reserved = activity.data?.get("reservedSeatCount") as? Long
                    val capacity = activity.data?.get("capacity") as? Long
                    if (reserved == null || capacity == null || reserved !in 1..capacity) {
                        throw EnrollmentFailure(Reason.INVALID_DATA)
                    }
                } catch (failure: FirebaseFirestoreException) {
                    if (failure.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw failure
                    // Rules verify the activity without exposing its contents when it is unpublished.
                }

                val timestamp = FieldValue.serverTimestamp()
                transaction.update(enrollmentRef, mapOf(
                    "status" to EnrollmentStatus.CANCELLED.name, "cancellationReason" to note,
                    "cancelledFromUpdatedAt" to expected, "updatedAt" to timestamp
                ))
                transaction.update(activityRef, mapOf(
                    "reservedSeatCount" to FieldValue.increment(-1L), "updatedAt" to timestamp
                ))
                Unit
            }.await()
        } catch (failure: FirebaseFirestoreException) {
            throw (failure.cause as? EnrollmentFailure ?: EnrollmentFailure(enrollmentTransactionFailureReason(failure.code.name)))
        }
    }

    override suspend fun completeOwnEnrollment(activityId: String, note: String?, revision: Instant) {
        val session = session()
        val text = note?.trim().orEmpty()
        val id = canonicalEnrollmentId(activityId, session.uid)
        if (!validCatalogId(activityId) || !validCatalogId(id) || text.length > 1000) {
            throw EnrollmentFailure(Reason.INVALID_INPUT)
        }
        val expected = try {
            Timestamp(revision.epochSecond, revision.nano)
        } catch (_: IllegalArgumentException) {
            throw EnrollmentFailure(Reason.INVALID_INPUT)
        }
        val db = FirebaseFirestore.getInstance(session.app)
        val activityRef = db.collection("activities").document(activityId)
        val enrollmentRef = db.collection("enrollments").document(id)
        try {
            db.runTransaction { transaction ->
                transaction.requireEligibleProfile(db, session.uid)
                val row = transaction.get(enrollmentRef).data ?: throw EnrollmentFailure(Reason.MISSING)
                val enrollment = decodeEnrollmentDocument(id, row, session.uid, activityId)
                if (enrollment.status != EnrollmentStatus.ACTIVE) throw EnrollmentFailure(Reason.CLOSED)
                if (enrollment.updatedAt != revision) throw EnrollmentFailure(Reason.CONFLICT)

                val activityFields = transaction.get(activityRef).data ?: throw EnrollmentFailure(Reason.MISSING)
                val activity = try {
                    decodeActivity(activityId, activityFields)
                } catch (_: ActivityFailure) {
                    throw EnrollmentFailure(Reason.INVALID_DATA)
                }
                if (activity.status != ActivityStatus.PUBLISHED) throw EnrollmentFailure(Reason.CLOSED)
                if ((activity.reservedSeatCount ?: 0) <= 0) throw EnrollmentFailure(Reason.INVALID_DATA)
                if (Instant.now() < activity.endsAt) throw EnrollmentFailure(Reason.NOT_ENDED)

                transaction.update(enrollmentRef, mapOf(
                    "status" to EnrollmentStatus.COMPLETED.name,
                    "completionNote" to (text.takeIf(String::isNotEmpty) ?: FieldValue.delete()),
                    "completedFromUpdatedAt" to expected,
                    "updatedAt" to FieldValue.serverTimestamp()
                ))
                Unit
            }.await()
        } catch (failure: FirebaseFirestoreException) {
            throw (failure.cause as? EnrollmentFailure ?: EnrollmentFailure(enrollmentTransactionFailureReason(failure.code.name)))
        }
    }

    override suspend fun listParticipantPage(activityId: String, after: EnrollmentCursor?): RosterPage {
        if (!validCatalogId(activityId) || after?.id?.let { !it.startsWith(enrollmentIdPrefix(activityId)) } == true) {
            throw EnrollmentFailure(Reason.INVALID_INPUT)
        }
        val session = session()
        return enrollmentRead {
            val documents = session.activityEnrollments(activityId).enrollmentPage(after)
                .get(Source.SERVER).await().documents
            val items = documents.take(PAGE_SIZE).map { decodeRosterParticipant(it.id, it.data, activityId) }
            val next = if (documents.size > PAGE_SIZE)
                items.last().enrollment.let { EnrollmentCursor(it.id, it.updatedAt) }
            else null
            RosterPage(items, next)
        }
    }

    override suspend fun getParticipant(activityId: String, studentId: String): RosterParticipant? =
        readParticipant(session(), activityId, studentId)

    private suspend fun readParticipant(session: Session, activityId: String, studentId: String): RosterParticipant? {
        if (!validCatalogId(activityId) || !validCatalogId(studentId) ||
            !validCatalogId(canonicalEnrollmentId(activityId, studentId))
        ) throw EnrollmentFailure(Reason.INVALID_INPUT)
        return enrollmentRead {
            val documents = session.activityEnrollments(activityId).whereEqualTo("studentId", studentId)
                .limit(2).get(Source.SERVER).await().documents
            if (documents.size > 1) throw EnrollmentFailure(Reason.INVALID_DATA)
            documents.firstOrNull()?.let { decodeRosterParticipant(it.id, it.data, activityId, studentId) }
        }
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

    override suspend fun createRosterInvitation(activityId: String): RosterInvitation {
        if (!validCatalogId(activityId)) throw EnrollmentFailure(Reason.INVALID_INPUT)
        val session = session()
        val db = FirebaseFirestore.getInstance(session.app)
        val code = ByteArray(16).apply { SecureRandom().nextBytes(this) }.joinToString("") { "%02x".format(it) }
        // Leave room for small clock differences while Rules enforce the ten-minute maximum.
        val expiry = Instant.now().plusSeconds(595)
        return enrollmentRead {
            val fields = db.collection("users").document(session.uid).get(Source.SERVER).await().data
            val profile = (decodeSessionProfile(session.uid, fields) as? ProfileObservation.Verified)?.profile
            if (profile?.canManageOwnEnrollments() != true) throw EnrollmentFailure(Reason.ACCESS)
            db.collection("rosterInvitations").document(code).set(mapOf(
                "activityId" to activityId, "participantUid" to session.uid, "participantDisplayName" to profile.displayName,
                "createdAt" to FieldValue.serverTimestamp(), "expiresAt" to Timestamp(expiry.epochSecond, expiry.nano),
                "redeemedAt" to null
            )).await()
            RosterInvitation(code, expiry)
        }
    }

    override suspend fun inspectRosterInvitation(activityId: String, code: String): ParticipantIdentity {
        val data = readInvitation(activityId, code, session())
        if (data["redeemedAt"] != null) throw EnrollmentFailure(Reason.INELIGIBLE_PARTICIPANT)
        return data.invitedIdentity()
    }

    override suspend fun wasRosterInvitationRedeemed(activityId: String, code: String): Boolean {
        val session = session()
        return try {
            val data = readInvitation(activityId, code, session)
            data["redeemedAt"] is Timestamp && data["redeemedBy"] == session.uid
        } catch (failure: EnrollmentFailure) {
            if (failure.reason == Reason.INELIGIBLE_PARTICIPANT) false else throw failure
        }
    }

    private suspend fun readInvitation(activityId: String, code: String, session: Session): Map<String, Any?> {
        requireInvitationInput(activityId, code)
        return enrollmentRead {
            val data = invitationRead {
                FirebaseFirestore.getInstance(session.app).collection("rosterInvitations").document(code)
                    .get(Source.SERVER).await().data
            }
            if (data?.get("activityId") != activityId) throw EnrollmentFailure(Reason.INELIGIBLE_PARTICIPANT)
            data
        }
    }

    override suspend fun redeemRosterInvitation(activityId: String, code: String) {
        requireInvitationInput(activityId, code)
        val session = session()
        val db = FirebaseFirestore.getInstance(session.app)
        val invitationRef = db.collection("rosterInvitations").document(code)
        val activityRef = db.collection("activities").document(activityId)
        val witnessRef = db.collection("_rosterAdditions").document(activityId)
        try {
            db.runTransaction { tx ->
                val manager = tx.readProfile(db, session.uid)
                val activityData = tx.get(activityRef).data ?: throw EnrollmentFailure(Reason.MISSING)
                val activity = try { decodeActivity(activityId, activityData) }
                catch (_: ActivityFailure) { throw EnrollmentFailure(Reason.INVALID_DATA) }
                if (!manager.canManageActivity(activity)) throw EnrollmentFailure(Reason.ACCESS)
                val invitation = invitationRead { tx.get(invitationRef).data }
                if (invitation?.get("activityId") != activityId || invitation["redeemedAt"] != null) {
                    throw EnrollmentFailure(Reason.INELIGIBLE_PARTICIPANT)
                }
                val participant = invitation.invitedIdentity()
                val id = canonicalEnrollmentId(activityId, participant.studentId)
                if (!validCatalogId(id)) throw EnrollmentFailure(Reason.INVALID_DATA)
                val enrollmentRef = db.collection("enrollments").document(id)
                val previous = try {
                    tx.get(enrollmentRef).data?.let { decodeEnrollmentDocument(id, it, participant.studentId, activityId) }
                } catch (error: FirebaseFirestoreException) {
                    if (error.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw error
                    // An absent target has no stored activity to authorize this read. Rules validate the create below.
                    null
                }
                when (previous?.status) {
                    EnrollmentStatus.ACTIVE -> throw EnrollmentFailure(Reason.ALREADY_ENROLLED)
                    EnrollmentStatus.COMPLETED -> throw EnrollmentFailure(Reason.CLOSED)
                    EnrollmentStatus.CANCELLED, null -> Unit
                }
                if (activity.status != ActivityStatus.PUBLISHED || Instant.now() >= activity.startsAt) {
                    throw EnrollmentFailure(Reason.CLOSED)
                }
                val reserved = activity.reservedSeatCount ?: throw EnrollmentFailure(Reason.INVALID_DATA)
                if (reserved >= activity.capacity) throw EnrollmentFailure(Reason.FULL)
                val timestamp = FieldValue.serverTimestamp()
                tx.set(enrollmentRef, mapOf(
                    "activityId" to activityId, "studentId" to participant.studentId,
                    "participantDisplayName" to participant.displayName, "status" to EnrollmentStatus.ACTIVE.name,
                    "createdAt" to (previous?.let { Timestamp(it.createdAt.epochSecond, it.createdAt.nano) } ?: timestamp),
                    "updatedAt" to timestamp
                ))
                tx.update(activityRef, mapOf("reservedSeatCount" to reserved + 1L, "updatedAt" to timestamp))
                tx.update(invitationRef, mapOf("redeemedAt" to timestamp, "redeemedBy" to session.uid))
                tx.set(witnessRef, mapOf("code" to code, "enrollmentId" to id, "updatedAt" to timestamp))
                Unit
            }.await()
        } catch (failure: FirebaseFirestoreException) {
            (failure.cause as? EnrollmentFailure)?.let { throw it }
            val reason = enrollmentTransactionFailureReason(failure.code.name)
            throw EnrollmentFailure(if (reason == Reason.ACCESS) Reason.CONFLICT else reason)
        }
    }

    private fun requireInvitationInput(activityId: String, code: String) {
        if (!validCatalogId(activityId) || !validRosterCode(code)) throw EnrollmentFailure(Reason.INVALID_INPUT)
    }

    private fun Map<String, Any?>.invitedIdentity(): ParticipantIdentity {
        val uid = (get("participantUid") as? String)?.takeIf(::validCatalogId) ?: throw EnrollmentFailure(Reason.INVALID_DATA)
        val name = (get("participantDisplayName") as? String)?.takeIf { it.isNotEmpty() && it.length <= 100 }
            ?: throw EnrollmentFailure(Reason.INVALID_DATA)
        return ParticipantIdentity(uid, name)
    }

    override suspend fun removeParticipant(activityId: String, studentId: String, revision: Instant) {
        val session = session()
        if (!validCatalogId(activityId) || !validCatalogId(studentId)) throw EnrollmentFailure(Reason.INVALID_INPUT)
        val id = canonicalEnrollmentId(activityId, studentId)
        if (!validCatalogId(id)) throw EnrollmentFailure(Reason.INVALID_INPUT)
        val expected = try {
            Timestamp(revision.epochSecond, revision.nano)
        } catch (_: IllegalArgumentException) {
            throw EnrollmentFailure(Reason.INVALID_INPUT)
        }

        val db = FirebaseFirestore.getInstance(session.app)
        val activityRef = db.collection("activities").document(activityId)
        val enrollmentRef = db.collection("enrollments").document(id)
        val witnessRef = db.collection("_rosterRemovals").document(activityId)
        try {
            db.runTransaction { transaction ->
                val manager = transaction.readProfile(db, session.uid)
                val activityFields = transaction.get(activityRef).data ?: throw EnrollmentFailure(Reason.MISSING)
                val activity = try {
                    decodeActivity(activityId, activityFields)
                } catch (_: ActivityFailure) {
                    throw EnrollmentFailure(Reason.INVALID_DATA)
                }
                if (!manager.canManageActivity(activity)) throw EnrollmentFailure(Reason.ACCESS)

                val fields = transaction.get(enrollmentRef).data ?: throw EnrollmentFailure(Reason.MISSING)
                val enrollment = decodeEnrollmentDocument(id, fields, studentId, activityId)
                if (enrollment.status != EnrollmentStatus.ACTIVE) throw EnrollmentFailure(Reason.CLOSED)
                if (enrollment.updatedAt != revision) throw EnrollmentFailure(Reason.CONFLICT)
                val reserved = activity.reservedSeatCount ?: throw EnrollmentFailure(Reason.INVALID_DATA)
                if (reserved <= 0) throw EnrollmentFailure(Reason.INVALID_DATA)

                val timestamp = FieldValue.serverTimestamp()
                transaction.update(enrollmentRef, mapOf(
                    "status" to EnrollmentStatus.CANCELLED.name,
                    "cancellationReason" to ORGANIZER_CANCELLATION_REASON,
                    "cancelledFromUpdatedAt" to expected,
                    "updatedAt" to timestamp
                ))
                transaction.update(activityRef, mapOf("reservedSeatCount" to reserved - 1L, "updatedAt" to timestamp))
                transaction.set(witnessRef, mapOf("enrollmentId" to id, "updatedAt" to timestamp))
                Unit
            }.await()
        } catch (failure: FirebaseFirestoreException) {
            (failure.cause as? EnrollmentFailure)?.let { throw it }
            val reason = enrollmentTransactionFailureReason(failure.code.name)
            if (reason == Reason.ACCESS) {
                // A competing commit can invalidate the Rules check before the SDK retries.
                val current = try {
                    readParticipant(session, activityId, studentId)?.enrollment
                } catch (_: EnrollmentFailure) {
                    null
                }
                if (current != null && current.updatedAt != revision) throw EnrollmentFailure(Reason.CONFLICT)
            }
            throw EnrollmentFailure(reason)
        }
    }

    private fun participantRequest(activityId: String, studentId: String): JSONObject {
        if (!validCatalogId(studentId)) throw EnrollmentFailure(Reason.INVALID_INPUT)
        return activityRequest(activityId).put("studentId", studentId)
    }

    private suspend fun readOwn(session: Session, activityId: String): Enrollment? {
        if (!validCatalogId(activityId)) throw EnrollmentFailure(Reason.INVALID_INPUT)
        val id = canonicalEnrollmentId(activityId, session.uid)
        if (!validCatalogId(id)) throw EnrollmentFailure(Reason.INVALID_INPUT)
        return enrollmentRead {
            val document = FirebaseFirestore.getInstance(session.app).collection("enrollments")
                .document(id).get(Source.SERVER).await()
            if (document.exists()) decodeEnrollmentDocument(id, document.data, session.uid, activityId) else null
        }
    }

    private fun Session.ownEnrollments() =
        FirebaseFirestore.getInstance(app).collection("enrollments").whereEqualTo("studentId", uid)

    private fun Session.activityEnrollments(activityId: String) =
        FirebaseFirestore.getInstance(app).collection("enrollments").whereEqualTo("activityId", activityId)

    private fun Query.enrollmentPage(after: EnrollmentCursor?): Query {
        val ordered = orderBy("updatedAt", DESCENDING).orderBy(FieldPath.documentId(), DESCENDING)
        val page = if (after == null) ordered else {
            if (!validCatalogId(after.id)) throw EnrollmentFailure(Reason.INVALID_INPUT)
            val revision = try {
                Timestamp(after.updatedAt.epochSecond, after.updatedAt.nano)
            } catch (_: IllegalArgumentException) {
                throw EnrollmentFailure(Reason.INVALID_INPUT)
            }
            ordered.startAfter(revision, after.id)
        }
        return page.limit(PAGE_SIZE + 1L)
    }

    private fun Transaction.requireEligibleProfile(db: FirebaseFirestore, uid: String): UserProfile {
        val profile = readProfile(db, uid)
        if (!profile.canManageOwnEnrollments()) throw EnrollmentFailure(Reason.ACCESS)
        return profile
    }

    private fun Transaction.readProfile(db: FirebaseFirestore, uid: String): UserProfile {
        val observation = decodeSessionProfile(uid, get(db.collection("users").document(uid)).data)
        return (observation as? ProfileObservation.Verified)?.profile ?: throw EnrollmentFailure(Reason.ACCESS)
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
        val app = configuredFirebaseApp(applicationContext) ?: throw EnrollmentFailure(Reason.UNAVAILABLE)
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

    private companion object {
        const val PAGE_SIZE = 25
        const val ORGANIZER_CANCELLATION_REASON = "Prijavu je otkazao organizator aktivnosti."
    }
}

private fun enrollmentIdPart(value: String): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray())

private fun enrollmentIdPrefix(activityId: String): String = "v1.${enrollmentIdPart(activityId)}."

internal fun canonicalEnrollmentId(activityId: String, uid: String): String =
    enrollmentIdPrefix(activityId) + enrollmentIdPart(uid)

internal fun enrollmentTransactionFailureReason(code: String): Reason = when (code) {
    "PERMISSION_DENIED", "UNAUTHENTICATED" -> Reason.ACCESS
    "NOT_FOUND" -> Reason.MISSING
    "INVALID_ARGUMENT" -> Reason.INVALID_INPUT
    "ALREADY_EXISTS" -> Reason.ALREADY_ENROLLED
    "ABORTED", "FAILED_PRECONDITION" -> Reason.CONFLICT
    else -> Reason.OUTCOME_UNKNOWN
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


private suspend fun <T> enrollmentRead(operation: suspend () -> T): T = try {
    operation()
} catch (failure: FirebaseFirestoreException) {
    throw EnrollmentFailure(when (failure.code) {
        FirebaseFirestoreException.Code.PERMISSION_DENIED, FirebaseFirestoreException.Code.UNAUTHENTICATED -> Reason.ACCESS
        FirebaseFirestoreException.Code.UNAVAILABLE, FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
        FirebaseFirestoreException.Code.ABORTED, FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED -> Reason.NETWORK
        FirebaseFirestoreException.Code.INVALID_ARGUMENT -> Reason.INVALID_INPUT
        FirebaseFirestoreException.Code.FAILED_PRECONDITION -> Reason.UNAVAILABLE
        else -> Reason.UNEXPECTED
    })
}

private inline fun <T> invitationRead(operation: () -> T): T = try {
    operation()
} catch (error: FirebaseFirestoreException) {
    if (error.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) {
        throw EnrollmentFailure(Reason.INELIGIBLE_PARTICIPANT)
    }
    throw error
}
