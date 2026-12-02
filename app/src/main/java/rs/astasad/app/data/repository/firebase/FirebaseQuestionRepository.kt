package rs.astasad.app.data.repository.firebase

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query.Direction.DESCENDING
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import rs.astasad.app.data.model.ForumContentStatus
import rs.astasad.app.data.model.Question
import rs.astasad.app.data.repository.QuestionCursor
import rs.astasad.app.data.repository.QuestionDetails
import rs.astasad.app.data.repository.QuestionFailure
import rs.astasad.app.data.repository.QuestionFailure.Reason
import rs.astasad.app.data.repository.QuestionPage
import rs.astasad.app.data.repository.QuestionRepository
import rs.astasad.app.data.repository.isQuestionTag
import rs.astasad.app.data.repository.matchesQuestionSearch
import rs.astasad.app.data.repository.normalizedQuestionTag
import rs.astasad.app.data.repository.validatedQuestion

class FirebaseQuestionRepository(context: Context, private val expectedUid: String) : QuestionRepository {
    private val applicationContext = context.applicationContext
    private val app get() = FirebaseApp.initializeApp(applicationContext)
        ?: throw QuestionFailure(Reason.CONFIGURATION_UNAVAILABLE)
    private val db get() = FirebaseFirestore.getInstance(app)
    private val questions get() = db.collection("questions")

    override suspend fun listQuestions(search: String?, tag: String?, schoolId: String?): List<Question> =
        listQuestionPage(tag, schoolId).questions.filter { it.matchesQuestionSearch(search.orEmpty().trim()) }

    override suspend fun listQuestionPage(tag: String?, schoolId: String?, after: QuestionCursor?): QuestionPage =
        questionOperation {
            if (schoolId != null) requireQuestionId(schoolId)
            var query = publishedQuestions()
            schoolId?.let { query = query.whereEqualTo("schoolId", it) }
            tag?.normalizedQuestionTag()?.takeIf(String::isNotEmpty)?.let {
                if (!it.isQuestionTag()) throw QuestionFailure(Reason.INVALID_INPUT)
                query = query.whereArrayContains("tags", it)
            }
            query = query.orderBy("createdAt", DESCENDING).orderBy(FieldPath.documentId(), DESCENDING)
            after?.let {
                requireQuestionId(it.id)
                val timestamp = try {
                    Timestamp(it.createdAt.epochSecond, it.createdAt.nano)
                } catch (_: IllegalArgumentException) {
                    throw QuestionFailure(Reason.INVALID_INPUT, it.id)
                }
                query = query.startAfter(timestamp, it.id)
            }
            val snapshots = query.limit(PAGE_SIZE + 1L).get(Source.SERVER).await().documents
            val rows = snapshots.take(PAGE_SIZE).map { it.toQuestion() }
            val next = if (snapshots.size > PAGE_SIZE) rows.last().let { QuestionCursor(it.createdAt, it.id) } else null
            QuestionPage(rows, next)
        }

    override suspend fun getQuestion(questionId: String): Question? {
        requireQuestionId(questionId)
        return questionOperation(questionId) {
            publishedQuestions().whereEqualTo(FieldPath.documentId(), questionId).limit(1)
                .get(Source.SERVER).await().documents.firstOrNull()?.toQuestion()
        }
    }

    override suspend fun createQuestion(details: QuestionDetails): Question {
        val fields = details.validatedQuestion()
        fields.schoolId?.let(::requireQuestionId)
        if (FirebaseAuth.getInstance(app).currentUser?.uid != expectedUid) throw QuestionFailure(Reason.PERMISSION_DENIED)
        val document = questions.document()
        val body = mapOf(
            "title" to fields.title, "body" to fields.body, "tags" to fields.tags, "schoolId" to fields.schoolId,
            "authorId" to expectedUid, "status" to ForumContentStatus.PUBLISHED.name,
            "publishedAnswerCount" to 0L, "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        try {
            questionOperation(document.id) {
                // Use a server transaction so offline publication does not queue an unacknowledged write.
                db.runTransaction { transaction -> transaction.set(document, body); Unit }.await()
            }
        } catch (failure: QuestionFailure) {
            if (failure.reason == Reason.UNAVAILABLE || failure.reason == Reason.UNEXPECTED) {
                throw QuestionFailure(Reason.PUBLICATION_UNCERTAIN, document.id)
            }
            throw failure
        }
        val created = try {
            getQuestion(document.id)
        } catch (_: QuestionFailure) {
            null
        }
        return created ?: throw QuestionFailure(Reason.CREATED_RESULT_UNAVAILABLE, document.id)
    }

    override suspend fun updateOwnQuestion(questionId: String, details: QuestionDetails): Unit = unsupportedQuestionWrite()
    override suspend fun acceptAnswer(questionId: String, answerId: String): Unit = unsupportedQuestionWrite()
    override suspend fun hideQuestion(questionId: String): Unit = unsupportedQuestionWrite()

    private fun publishedQuestions() = questions.whereEqualTo("status", ForumContentStatus.PUBLISHED.name)

    private companion object { const val PAGE_SIZE = 25 }
}

private fun requireQuestionId(id: String) {
    if (!validCatalogId(id)) throw QuestionFailure(Reason.INVALID_INPUT, id)
}

private fun DocumentSnapshot.toQuestion(): Question =
    decodeQuestion(id, data ?: throw QuestionFailure(Reason.MALFORMED_DOCUMENT, id))

private fun unsupportedQuestionWrite(): Nothing = throw QuestionFailure(Reason.UNSUPPORTED)

private suspend fun <T> questionOperation(id: String? = null, block: suspend () -> T): T =
    try {
        val result = withTimeoutOrNull(15_000) { Result.success(block()) }
            ?: throw QuestionFailure(Reason.UNAVAILABLE, id)
        result.getOrThrow()
    } catch (failure: FirebaseFirestoreException) {
        val reason = when (failure.code) {
            FirebaseFirestoreException.Code.PERMISSION_DENIED, FirebaseFirestoreException.Code.UNAUTHENTICATED ->
                Reason.PERMISSION_DENIED
            FirebaseFirestoreException.Code.INVALID_ARGUMENT -> Reason.INVALID_INPUT
            FirebaseFirestoreException.Code.UNAVAILABLE, FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
            FirebaseFirestoreException.Code.ABORTED, FirebaseFirestoreException.Code.RESOURCE_EXHAUSTED -> Reason.UNAVAILABLE
            else -> Reason.UNEXPECTED
        }
        throw QuestionFailure(reason, id)
    }
