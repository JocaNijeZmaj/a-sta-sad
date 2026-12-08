package rs.astasad.app.data.repository.firebase

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.ProfileObservation
import rs.astasad.app.data.repository.SessionProfileRepository

internal class FirestoreSessionProfileRepository(context: Context) : SessionProfileRepository {
    private val applicationContext = context.applicationContext

    override fun observeOwnProfile(): Flow<ProfileObservation> = callbackFlow {
        val app = requireNotNull(configuredFirebaseApp(applicationContext))
        val uid = requireNotNull(FirebaseAuth.getInstance(app).currentUser?.uid)
        val listener = FirebaseFirestore.getInstance(app)
            .collection("users")
            .document(uid)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                when {
                    error?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED -> {
                        trySend(ProfileObservation.AccessDenied)
                        close()
                    }
                    error != null -> close(error)
                    snapshot == null -> close(IllegalStateException("Missing Firestore snapshot"))
                    snapshot.metadata.isFromCache || snapshot.metadata.hasPendingWrites() ->
                        trySend(ProfileObservation.Unverified)
                    else -> trySend(decodeSessionProfile(uid, snapshot.data))
                }
            }
        awaitClose { listener.remove() }
    }
}

internal fun decodeSessionProfile(uid: String, data: Map<String, Any?>?): ProfileObservation {
    if (data == null) return ProfileObservation.Missing
    if (!profileFields.containsAll(data.keys)) return ProfileObservation.Invalid
    val role = UserRole.entries.firstOrNull { it.name == data["role"] } ?: return ProfileObservation.Invalid
    val status = AccountStatus.entries.firstOrNull { it.name == data["status"] } ?: return ProfileObservation.Invalid
    val name = data["displayName"] as? String ?: return ProfileObservation.Invalid
    val email = data["email"] as? String ?: return ProfileObservation.Invalid
    val createdAt = data["createdAt"] as? Timestamp ?: return ProfileObservation.Invalid
    val updatedAt = data["updatedAt"] as? Timestamp ?: return ProfileObservation.Invalid
    val schoolId = data["schoolId"] as? String
    val programId = data["programId"] as? String
    val phone = data["phone"] as? String
    if (name.isEmpty() || name.length > 100 || email.isEmpty() || email.length > 254 ||
        updatedAt < createdAt ||
        !validOptionalId(data["schoolId"]) ||
        !validOptionalId(data["programId"]) ||
        (role == UserRole.PROFESSOR && schoolId == null) ||
        (data["phone"] != null && phone == null)
    ) return ProfileObservation.Invalid

    return ProfileObservation.Verified(
        UserProfile(uid, name, email, role, status, createdAt.toInstant(), schoolId, programId, phone)
    )
}

private val profileFields = setOf(
    "displayName", "email", "role", "status", "createdAt", "updatedAt", "schoolId", "programId", "phone",
    "invitationId", "managedFromUpdatedAt", "deactivatedAt"
)

private fun validOptionalId(value: Any?): Boolean =
    value == null || (value is String && value.isNotEmpty() && '/' !in value && value != "." && value != ".." &&
        value.toByteArray().size <= 1500 && !(value.length >= 4 && value.startsWith("__") && value.endsWith("__")))
