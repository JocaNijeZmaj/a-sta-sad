package rs.astasad.app.data.repository.firebase

import com.google.firebase.Timestamp
import rs.astasad.app.data.model.ForumContentStatus
import rs.astasad.app.data.model.Question
import rs.astasad.app.data.repository.QuestionFailure
import rs.astasad.app.data.repository.QuestionFailure.Reason

internal fun decodeQuestion(id: String, data: Map<String, Any?>): Question {
    fun malformed(): Nothing = throw QuestionFailure(Reason.MALFORMED_DOCUMENT, id)
    fun text(key: String): String = (data[key] as? String)?.takeIf(String::isNotBlank) ?: malformed()
    fun optionalId(key: String): String? =
        data[key]?.let { (it as? String)?.takeIf(::validCatalogId) ?: malformed() }
    fun time(key: String) = (data[key] as? Timestamp)?.toInstant() ?: malformed()

    val status = ForumContentStatus.entries.firstOrNull { it.name == data["status"] } ?: malformed()
    val author = text("authorId").takeIf(::validCatalogId) ?: malformed()
    val created = time("createdAt")
    val updated = time("updatedAt")
    val tags = (data["tags"] as? List<*>)?.map { (it as? String)?.takeIf(String::isNotBlank) ?: malformed() }
        ?: malformed()
    val count = (data["publishedAnswerCount"] as? Long)?.takeIf { it in 0..Int.MAX_VALUE.toLong() } ?: malformed()
    if (!validCatalogId(id) || updated < created) malformed()
    return Question(
        id, author, text("title"), text("body"), status, created, updated, optionalId("schoolId"), tags,
        optionalId("acceptedAnswerId"), count.toInt()
    )
}
