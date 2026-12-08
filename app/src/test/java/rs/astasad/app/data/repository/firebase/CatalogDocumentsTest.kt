package rs.astasad.app.data.repository.firebase

import com.google.firebase.Timestamp
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import rs.astasad.app.data.repository.CatalogFailure
import rs.astasad.app.data.repository.CatalogFailure.Reason

class CatalogDocumentsTest {
    private val audit = mapOf("createdAt" to Timestamp(1, 123), "updatedAt" to Timestamp(2, 456))
    private val school = audit + mapOf("name" to "Škola", "city" to "Grad", "description" to "Opis")
    private val program = audit + mapOf("schoolId" to "school-1", "title" to "Smer", "description" to "Opis")

    @Test
    fun documentsUseTheirActualIdAndRoundTripTimestamps() {
        val decodedSchool = decodeSchool("school-1", school + ("website" to "https://example.invalid"))
        val decodedProgram = decodeProgram("program-1", program + ("id" to "ignore-this-field"))
        assertEquals("school-1", decodedSchool.id)
        assertEquals("https://example.invalid", decodedSchool.website)
        assertEquals(Instant.ofEpochSecond(1, 123), decodedSchool.createdAt)
        assertNull(decodeSchool("school-1", school).website)
        assertNull(decodeSchool("school-1", school + ("website" to null)).website)
        assertEquals("program-1", decodedProgram.id)
        assertEquals(decodedSchool.id, decodedProgram.schoolId)
        assertEquals(Instant.ofEpochSecond(2, 456), decodedProgram.updatedAt)
    }

    @Test
    fun missingWronglyTypedAndReversedValuesAreMappingErrors() {
        val invalidSchools = listOf(
            school - "city",
            school + ("name" to ""),
            school + ("website" to 7),
            school + ("createdAt" to "yesterday"),
            school + ("updatedAt" to Timestamp(0, 0))
        )
        for (fields in invalidSchools) {
            val error = assertThrows(CatalogFailure::class.java) { decodeSchool("school-1", fields) }
            assertEquals(Reason.MALFORMED_DOCUMENT, error.reason)
            assertEquals("school-1", error.documentId)
        }
        for (fields in listOf(program - "title", program + ("schoolId" to "schools/wrong"), program - "updatedAt")) {
            val error = assertThrows(CatalogFailure::class.java) { decodeProgram("program-1", fields) }
            assertEquals(Reason.MALFORMED_DOCUMENT, error.reason)
            assertEquals("program-1", error.documentId)
        }
    }

    @Test
    fun idsAreSingleCanonicalPathsAndLimitedByUtf8Bytes() {
        assertTrue(validCatalogId("š".repeat(750)))
        for (id in listOf("", ".", "..", " bad", "bad/", "bad\n", "__reserved__", "š".repeat(751))) {
            assertFalse(validCatalogId(id))
            assertEquals(Reason.INVALID_INPUT, assertThrows(CatalogFailure::class.java) { requireCatalogId(id) }.reason)
        }
        assertEquals(Reason.INVALID_INPUT, assertThrows(CatalogFailure::class.java) { requireCatalogText(" ") }.reason)
    }

    @Test
    fun archivedRowsRetainTheirHistoricalFieldsAndRequireAValidReceipt() {
        val prior = Timestamp(2, 456)
        val archived = Timestamp(3, 0)
        val fields = mapOf("updatedAt" to archived, "archivedAt" to archived, "archivedFromUpdatedAt" to prior)
        assertEquals(archived.toInstant(), decodeSchool("school-1", school + fields).archivedAt)
        assertEquals("school-1", decodeProgram("program-1", program + fields).schoolId)
        assertNull(decodeSchool("school-1", school).archivedAt)
        assertThrows(CatalogFailure::class.java) { decodeSchool("school-1", school + ("archivedAt" to archived)) }
        assertThrows(CatalogFailure::class.java) {
            decodeProgram("program-1", program + fields + ("archivedFromUpdatedAt" to archived))
        }
    }

    @Test
    fun recoveryFromALostAcknowledgementConfirmsOnlyTheAttemptedRevision() {
        val prior = Timestamp(2, 456)
        val committed = Timestamp(3, 0)
        val receipt = mapOf(
            "archivedFromUpdatedAt" to prior, "archivedAt" to committed, "updatedAt" to committed
        )
        assertTrue(catalogArchiveReceiptMatches(receipt, prior))
        assertFalse(catalogArchiveReceiptMatches(receipt, Timestamp(2, 455)))
        assertFalse(catalogArchiveReceiptMatches(receipt - "archivedAt", prior))
        assertFalse(catalogArchiveReceiptMatches(receipt + ("updatedAt" to prior), prior))
    }

    @Test
    fun firestoreErrorsHaveDomainReasons() {
        assertEquals(Reason.PERMISSION_DENIED, firestoreFailureReason("PERMISSION_DENIED"))
        assertEquals(Reason.NOT_FOUND, firestoreFailureReason("NOT_FOUND"))
        assertEquals(Reason.UNAVAILABLE, firestoreFailureReason("UNAVAILABLE"))
    }
}
