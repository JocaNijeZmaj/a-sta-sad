package rs.astasad.app.data.repository.firebase

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query.Direction.DESCENDING
import com.google.firebase.firestore.Source
import com.google.firebase.firestore.Transaction
import java.time.Instant
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import rs.astasad.app.data.model.ForumContentStatus
import rs.astasad.app.data.model.Answer
import rs.astasad.app.data.repository.ANSWER_BODY_MAX
import rs.astasad.app.data.repository.AnswerCursor
import rs.astasad.app.data.repository.AnswerFailure
import rs.astasad.app.data.repository.AnswerFailure.Reason
import rs.astasad.app.data.repository.AnswerPage
import rs.astasad.app.data.repository.AnswerRepository
import rs.astasad.app.data.repository.AnswerSort

class FirebaseAnswerRepository(context: Context, private val expectedUid: String) : AnswerRepository {
    private val context = context.applicationContext
    private val app get() = configuredFirebaseApp(context) ?: throw AnswerFailure(Reason.UNAVAILABLE)

    override suspend fun listAnswers(questionId: String, sort: AnswerSort): List<Answer> =
        listAnswerPage(questionId, sort).answers

    override suspend fun listAnswerPage(questionId: String, sort: AnswerSort, after: AnswerCursor?): AnswerPage = read {
        var query = published(questionId)
        if (sort == AnswerSort.MOST_HELPFUL) query = query.orderBy("upvoteCount", DESCENDING)
        query = query.orderBy("createdAt", DESCENDING).orderBy(FieldPath.documentId(), DESCENDING)
        after?.let {
            requireId(it.id)
            val timestamp = try {
                Timestamp(it.createdAt.epochSecond, it.createdAt.nano)
            } catch (_: IllegalArgumentException) {
                throw AnswerFailure(Reason.INVALID_INPUT)
            }
            query = if (sort == AnswerSort.MOST_HELPFUL) query.startAfter(it.upvoteCount, timestamp, it.id)
                else query.startAfter(timestamp, it.id)
        }
        val snapshots = query.limit(PAGE_SIZE + 1L).get(Source.SERVER).await().documents
        val rows = snapshots.take(PAGE_SIZE).map { it.toAnswer() }
        AnswerPage(rows, if (snapshots.size > PAGE_SIZE) rows.last().let {
            AnswerCursor(it.createdAt, it.id, it.upvoteCount)
        } else null)
    }

    override suspend fun getAnswer(questionId: String, answerId: String): Answer? = read {
        requireId(questionId)
        requireId(answerId)
        currentUid()
        val db = FirebaseFirestore.getInstance(app)
        val snapshot = try {
            db.collection("answers").document(answerId).get(Source.SERVER).await()
        } catch (failure: FirebaseFirestoreException) {
            if (failure.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw failure
            // Missing and hidden answers are indistinguishable. Only return empty for a readable thread.
            val question = db.collection("questions").document(questionId).get(Source.SERVER).await()
            if (question.get("status") != "PUBLISHED" || question.metadata.hasPendingWrites()) throw failure
            return@read null
        }
        if (snapshot.metadata.hasPendingWrites()) throw AnswerFailure(Reason.UNAVAILABLE)
        snapshot.takeIf { it.exists() && it.get("questionId") == questionId && it.get("status") == "PUBLISHED" }
            ?.toAnswer()
    }

    override suspend fun createAnswer(questionId: String, body: String, answerId: String): Answer {
        val text = validatedBody(body)
        requireId(questionId)
        if (!answerUuid.matches(answerId)) throw AnswerFailure(Reason.INVALID_INPUT)
        val uid = currentUid()
        val db = FirebaseFirestore.getInstance(app)
        val answerRef = db.collection("answers").document(answerId)
        val questionRef = db.collection("questions").document(questionId)

        fun Answer.matchesPublication() = authorId == uid && this.questionId == questionId &&
            status == ForumContentStatus.PUBLISHED && this.body == text

        try {
            write {
                db.runTransaction<Unit> { tx ->
                    tx.requireAnswerRole(db, uid)
                    val question = tx.get(questionRef)
                    val count = question.publishedCount()
                    // Rules permit this full write only for a new ID. A replay is resolved by reading its receipt.
                    if (count == Int.MAX_VALUE.toLong()) throw AnswerFailure(Reason.INVALID_DATA)
                    tx.set(answerRef, mapOf(
                        "questionId" to questionId, "authorId" to uid, "body" to text, "status" to "PUBLISHED",
                        "upvoteCount" to 0, "createdAt" to FieldValue.serverTimestamp(), "updatedAt" to FieldValue.serverTimestamp()
                    ))
                    tx.update(questionRef, countPatch(1))
                    tx.set(db.collection("_answerChanges").document(questionId), marker(answerId, 1))
                    Unit
                }.await()
            }
        } catch (failure: AnswerFailure) {
            if (failure.reason !in setOf(Reason.WRITE_UNCERTAIN, Reason.PERMISSION_DENIED)) throw failure
            // A concurrent attempt with this same ID can already have committed the publication.
            val confirmed = readReceipt(answerId, uid)?.toAnswer()?.takeIf { it.matchesPublication() }
            return confirmed ?: throw failure
        }
        return readReceipt(answerId, uid)?.toAnswer()?.takeIf { it.matchesPublication() }
            ?: throw AnswerFailure(Reason.PUBLISHED_RESULT_UNAVAILABLE)
    }

    override suspend fun updateOwnAnswer(answerId: String, body: String, expectedUpdatedAt: Instant) =
        changeOwnAnswer(answerId, validatedBody(body), expectedUpdatedAt)

    override suspend fun deleteOwnAnswer(answerId: String, expectedUpdatedAt: Instant) =
        changeOwnAnswer(answerId, null, expectedUpdatedAt)

    private suspend fun changeOwnAnswer(answerId: String, body: String?, expectedUpdatedAt: Instant) {
        requireId(answerId)
        val uid = currentUid()
        val db = FirebaseFirestore.getInstance(app)
        val answerRef = db.collection("answers").document(answerId)
        val revision = try {
            Timestamp(expectedUpdatedAt.epochSecond, expectedUpdatedAt.nano)
        } catch (_: IllegalArgumentException) {
            throw AnswerFailure(Reason.INVALID_INPUT)
        }
        try {
            write {
                db.runTransaction<Unit> { tx ->
                    tx.requireAnswerRole(db, uid)
                    val snapshot = tx.get(answerRef)
                    if (!snapshot.exists()) throw AnswerFailure(Reason.NOT_FOUND)
                    val existing = snapshot.toAnswer()
                    if (existing.authorId != uid) throw AnswerFailure(Reason.PERMISSION_DENIED)
                    if (existing.status == ForumContentStatus.HIDDEN && body == null &&
                        snapshot.getTimestamp("previousUpdatedAt") == revision) return@runTransaction
                    if (existing.status != ForumContentStatus.PUBLISHED) throw AnswerFailure(Reason.NOT_FOUND)
                    if (existing.updatedAt != expectedUpdatedAt) throw AnswerFailure(Reason.CONFLICT)
                    if (body == existing.body) return@runTransaction
                    val patch = mutableMapOf<String, Any>(
                        "updatedAt" to FieldValue.serverTimestamp(), "previousUpdatedAt" to revision
                    )
                    if (body != null) {
                        patch["body"] = body
                    } else {
                        val questionRef = db.collection("questions").document(existing.questionId)
                        val question = tx.get(questionRef)
                        val count = question.publishedCount()
                        if (count == 0L) throw AnswerFailure(Reason.INVALID_DATA)
                        val parentPatch = countPatch(-1)
                        if (question.getString("acceptedAnswerId") == answerId) {
                            parentPatch["acceptedAnswerId"] = FieldValue.delete()
                        }
                        tx.update(questionRef, parentPatch)
                        tx.set(db.collection("_answerChanges").document(existing.questionId), marker(answerId, -1))
                        patch["status"] = "HIDDEN"
                    }
                    tx.update(answerRef, patch)
                    Unit
                }.await()
            }
        } catch (failure: AnswerFailure) {
            if (failure.reason != Reason.WRITE_UNCERTAIN) throw failure
            val receipt = readReceipt(answerId, uid)
            val confirmed = receipt?.toAnswer()
            val matches = confirmed != null && receipt.getTimestamp("previousUpdatedAt") == revision &&
                confirmed.updatedAt > expectedUpdatedAt &&
                (if (body == null) confirmed.status == ForumContentStatus.HIDDEN
                else confirmed.status == ForumContentStatus.PUBLISHED && confirmed.body == body)
            if (!matches) throw failure
        }
    }

    override suspend fun hideAnswer(answerId: String): Unit = throw AnswerFailure(Reason.UNSUPPORTED)

    private fun currentUid(): String = FirebaseAuth.getInstance(app).currentUser?.uid
        ?.takeIf { it == expectedUid } ?: throw AnswerFailure(Reason.PERMISSION_DENIED)

    private suspend fun readReceipt(answerId: String, uid: String): DocumentSnapshot? = try {
        read {
            if (currentUid() != uid) throw AnswerFailure(Reason.PERMISSION_DENIED)
            val db = FirebaseFirestore.getInstance(app)
            if (!db.collection("users").document(uid).get(Source.SERVER).await().hasAnswerRole()) {
                throw AnswerFailure(Reason.PERMISSION_DENIED)
            }
            db.collection("answers").document(answerId).get(Source.SERVER).await().takeIf { it.exists() && !it.metadata.hasPendingWrites() }
                ?.takeIf { it.getString("authorId") == uid }
        }
    } catch (_: AnswerFailure) {
        null
    }

    private fun published(questionId: String) = FirebaseFirestore.getInstance(app).collection("answers")
        .whereEqualTo("questionId", requireId(questionId)).whereEqualTo("status", "PUBLISHED")

    companion object {
        private const val PAGE_SIZE = 25
        private val answerUuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
    }
}

private fun Transaction.requireAnswerRole(db: FirebaseFirestore, uid: String) {
    if (!get(db.collection("users").document(uid)).hasAnswerRole()) {
        throw AnswerFailure(Reason.PERMISSION_DENIED)
    }
}

private fun DocumentSnapshot.hasAnswerRole(): Boolean =
    get("status") == "ACTIVE" && get("role") in setOf("STUDENT", "PROFESSOR")

private fun DocumentSnapshot.publishedCount(): Long {
    if (get("status") != "PUBLISHED") throw AnswerFailure(Reason.NOT_FOUND)
    return (get("publishedAnswerCount") as? Long)?.takeIf { it in 0..Int.MAX_VALUE.toLong() }
        ?: throw AnswerFailure(Reason.INVALID_DATA)
}

private fun countPatch(delta: Long) = mutableMapOf<String, Any>(
    "publishedAnswerCount" to FieldValue.increment(delta), "updatedAt" to FieldValue.serverTimestamp()
)

private fun marker(answerId: String, delta: Int) = mapOf(
    "answerId" to answerId, "delta" to delta, "updatedAt" to FieldValue.serverTimestamp()
)

private suspend fun write(block: suspend () -> Unit) {
    try {
        withTimeoutOrNull(20_000) {
            block()
            true
        } ?: throw AnswerFailure(Reason.WRITE_UNCERTAIN)
    } catch (failure: FirebaseFirestoreException) {
        throw AnswerFailure(when (failure.code) {
            FirebaseFirestoreException.Code.PERMISSION_DENIED,
            FirebaseFirestoreException.Code.UNAUTHENTICATED -> Reason.PERMISSION_DENIED
            FirebaseFirestoreException.Code.INVALID_ARGUMENT -> Reason.INVALID_INPUT
            FirebaseFirestoreException.Code.NOT_FOUND -> Reason.NOT_FOUND
            FirebaseFirestoreException.Code.ABORTED -> Reason.CONFLICT
            else -> Reason.WRITE_UNCERTAIN
        })
    }
}

private fun requireId(id: String): String = id.takeIf(::validCatalogId) ?: throw AnswerFailure(Reason.INVALID_INPUT)

private fun validatedBody(body: String) = body.trim().takeIf { it.isNotBlank() && it.length <= ANSWER_BODY_MAX }
    ?: throw AnswerFailure(Reason.INVALID_INPUT)

private fun DocumentSnapshot.toAnswer() = decodeAnswer(id, data ?: throw AnswerFailure(Reason.INVALID_DATA))

private suspend fun <T> read(block: suspend () -> T): T = try {
    val result = withTimeoutOrNull(15_000) { Result.success(block()) } ?: throw AnswerFailure(Reason.UNAVAILABLE)
    result.getOrThrow()
} catch (failure: FirebaseFirestoreException) {
    throw AnswerFailure(when (failure.code) {
        FirebaseFirestoreException.Code.PERMISSION_DENIED, FirebaseFirestoreException.Code.UNAUTHENTICATED -> Reason.PERMISSION_DENIED
        FirebaseFirestoreException.Code.INVALID_ARGUMENT -> Reason.INVALID_INPUT
        FirebaseFirestoreException.Code.UNAVAILABLE, FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
        FirebaseFirestoreException.Code.ABORTED -> Reason.UNAVAILABLE
        else -> Reason.UNEXPECTED
    })
}
