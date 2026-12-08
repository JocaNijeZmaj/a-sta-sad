package rs.astasad.app.data.repository.firebase

import com.google.firebase.Timestamp
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Test
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.ProfileObservation

class FirestoreSessionProfileTest {
    private val fields = mapOf(
        "displayName" to "Demo",
        "email" to "student@example.invalid",
        "role" to "HIGHSCHOOL_STUDENT",
        "status" to "ACTIVE",
        "createdAt" to Timestamp(1, 123),
        "updatedAt" to Timestamp(2, 0)
    )

    @Test
    fun validProfileUsesDocumentIdAndStoredRoleAndStatus() {
        val result = decodeSessionProfile("profile-id", fields + ("status" to "BANNED")) as ProfileObservation.Verified
        assertEquals("profile-id", result.profile.id)
        assertEquals(UserRole.HIGHSCHOOL_STUDENT, result.profile.role)
        assertEquals(AccountStatus.BANNED, result.profile.status)
        assertEquals(Instant.ofEpochSecond(1, 123), result.profile.createdAt)
    }

    @Test
    fun rejectsMissingUnknownAndWronglyTypedProfileData() {
        assertEquals(ProfileObservation.Missing, decodeSessionProfile("viewer", null))
        assertEquals(ProfileObservation.Invalid, decodeSessionProfile("viewer", fields - "role"))
        assertEquals(ProfileObservation.Invalid, decodeSessionProfile("viewer", fields - "updatedAt"))
        for (invalid in listOf(
            "role" to "SUPER_ADMIN", "role" to "PROFESSOR", "status" to true, "status" to "UNKNOWN",
            "createdAt" to "yesterday", "updatedAt" to Timestamp(0, 0), "schoolId" to "a/b",
            "programId" to 2, "phone" to false, "extra" to true
        )) {
            assertEquals(ProfileObservation.Invalid, decodeSessionProfile("viewer", fields + invalid))
        }
    }
}
