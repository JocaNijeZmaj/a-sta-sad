package rs.astasad.app.data.repository.firebase

import com.google.firebase.Timestamp
import rs.astasad.app.data.model.Answer
import rs.astasad.app.data.model.ForumContentStatus
import rs.astasad.app.data.repository.AnswerFailure
import rs.astasad.app.data.repository.AnswerFailure.Reason

internal fun decodeAnswer(id: String, data: Map<String, Any?>): Answer {
    fun malformed(): Nothing = throw AnswerFailure(Reason.INVALID_DATA)
    fun identifier(key: String) = (data[key] as? String)?.takeIf(::validCatalogId) ?: malformed()
    fun time(key: String) = (data[key] as? Timestamp)?.toInstant() ?: malformed()
    val createdAt = time("createdAt")
    val updatedAt = time("updatedAt")
    val body = (data["body"] as? String)?.takeIf(String::isNotBlank) ?: malformed()
    val status = ForumContentStatus.entries.firstOrNull { it.name == data["status"] } ?: malformed()
    val votes = (data["upvoteCount"] as? Long)?.takeIf { it in 0..Int.MAX_VALUE.toLong() } ?: malformed()
    if (!validCatalogId(id) || updatedAt < createdAt) malformed()
    return Answer(id, identifier("questionId"), identifier("authorId"), body, status, createdAt, updatedAt, votes.toInt())
}
