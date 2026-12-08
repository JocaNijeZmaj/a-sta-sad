package rs.astasad.app.data.repository.firebase

import com.google.firebase.Timestamp
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import rs.astasad.app.data.model.ForumContentStatus
import rs.astasad.app.data.repository.AnswerFailure

class AnswerDocumentsTest {
    @Test
    fun seededShapeMapsCountsAndPreciseTimestampAndRejectsMalformedFields() {
        val fields = mapOf(
            "questionId" to "question", "authorId" to "professor", "body" to "Odgovor", "upvoteCount" to 1L,
            "status" to "PUBLISHED", "createdAt" to Timestamp(123, 1000), "updatedAt" to Timestamp(124, 0)
        )
        val answer = decodeAnswer("answer", fields)
        assertEquals("question", answer.questionId)
        assertEquals(ForumContentStatus.PUBLISHED, answer.status)
        assertEquals(1, answer.upvoteCount)
        assertEquals(Instant.ofEpochSecond(123, 1000), answer.createdAt)
        for (invalid in listOf(
            fields - "upvoteCount", fields + ("questionId" to "/bad"), fields + ("body" to " "),
            fields + ("status" to "unknown"), fields + ("upvoteCount" to -1), fields + ("updatedAt" to Timestamp(10, 0))
        )) {
            assertEquals(AnswerFailure.Reason.INVALID_DATA,
                assertThrows(AnswerFailure::class.java) { decodeAnswer("answer", invalid) }.reason)
        }
    }
}
