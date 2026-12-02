package rs.astasad.app.data.repository.firebase

import com.google.firebase.Timestamp
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import rs.astasad.app.data.model.ForumContentStatus
import rs.astasad.app.data.repository.QuestionDetails
import rs.astasad.app.data.repository.QuestionFailure
import rs.astasad.app.data.repository.QuestionFailure.Reason
import rs.astasad.app.data.repository.validatedQuestion

class QuestionDocumentsTest {
    private val seeded = mapOf(
        "authorId" to "author", "title" to "Naslov", "body" to "Tekst", "tags" to listOf("upis"),
        "schoolId" to "school", "status" to "PUBLISHED", "publishedAnswerCount" to 2L,
        "createdAt" to Timestamp(100, 1000), "updatedAt" to Timestamp(101, 0), "acceptedAnswerId" to "answer"
    )

    @Test
    fun mapsSeededAndOptionalFieldsAndPreservesCursorPrecision() {
        val question = decodeQuestion("seeded", seeded)
        assertEquals(ForumContentStatus.PUBLISHED, question.status)
        assertEquals(Instant.ofEpochSecond(100, 1000), question.createdAt)
        assertEquals(2, question.publishedAnswerCount)
        assertEquals(listOf("upis"), question.tags)
        assertEquals("answer", question.acceptedAnswerId)
        val withoutOptional = decodeQuestion("seeded", seeded - setOf("schoolId", "acceptedAnswerId"))
        assertNull(withoutOptional.schoolId)
        assertNull(withoutOptional.acceptedAnswerId)
    }

    @Test
    fun rejectsMalformedDocumentsAndInvalidPublicationFields() {
        for (change in listOf(
            mapOf("tags" to listOf(5)), mapOf("status" to "UNKNOWN"), mapOf("title" to " "),
            mapOf("authorId" to "bad/id"), mapOf("publishedAnswerCount" to 2.0), mapOf("publishedAnswerCount" to -1L),
            mapOf("updatedAt" to Timestamp(98, 0)), mapOf("schoolId" to true)
        )) {
            assertEquals(Reason.MALFORMED_DOCUMENT,
                assertThrows(QuestionFailure::class.java) { decodeQuestion("invalid", seeded + change) }.reason)
        }
        val valid = QuestionDetails(" Naslov ", " Tekst ", listOf(" ČLANSTVO "))
        assertEquals(QuestionDetails("Naslov", "Tekst", listOf("članstvo")), valid.validatedQuestion())
        for (bad in listOf(valid.copy(body = " "), valid.copy(title = "a".repeat(121)),
            valid.copy(tags = listOf("Upis", "upis")), valid.copy(tags = listOf("problem!")))) {
            assertEquals(Reason.INVALID_INPUT,
                assertThrows(QuestionFailure::class.java) { bad.validatedQuestion() }.reason)
        }
    }
}
