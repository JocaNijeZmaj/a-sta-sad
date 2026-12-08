package rs.astasad.app.data.repository.firebase

import android.content.Context
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.tasks.await
import rs.astasad.app.data.repository.AccountInvitationRepository
import rs.astasad.app.data.repository.InvitationFailure
import rs.astasad.app.data.repository.InvitationFailure.Reason
import rs.astasad.app.data.repository.validAccountInvitationCode

internal class FirebaseAccountInvitationRepository(context: Context) : AccountInvitationRepository {
    private val applicationContext = context.applicationContext
    private val app get() = configuredFirebaseApp(applicationContext) ?: throw InvitationFailure(Reason.UNAVAILABLE)
    private val auth get() = FirebaseAuth.getInstance(app)

    override suspend fun register(email: String, password: String) = invitationOperation {
        if (auth.currentUser != null) throw InvitationFailure(Reason.UNAVAILABLE)
        auth.createUserWithEmailAndPassword(email, password).await()
        Unit
    }

    override suspend fun sendVerification(uid: String) = invitationOperation {
        val user = auth.currentUser?.takeIf { it.uid == uid } ?: throw InvitationFailure(Reason.UNAVAILABLE)
        user.sendEmailVerification().await()
        Unit
    }

    override suspend fun sendPasswordReset(email: String) = invitationOperation {
        if (auth.currentUser != null) throw InvitationFailure(Reason.UNAVAILABLE)
        auth.sendPasswordResetEmail(email).await()
        Unit
    }

    override suspend fun redeem(uid: String, code: String) = invitationOperation {
        if (!validAccountInvitationCode(code)) throw InvitationFailure(Reason.INVALID_CODE)
        val user = auth.currentUser?.takeIf { it.uid == uid } ?: throw InvitationFailure(Reason.UNAVAILABLE)
        user.reload().await()
        if (!user.isEmailVerified) throw InvitationFailure(Reason.VERIFY_EMAIL)
        user.getIdToken(true).await()
        if (auth.currentUser?.uid != uid) throw InvitationFailure(Reason.UNAVAILABLE)
        val db = FirebaseFirestore.getInstance(app)
        val profile = db.collection("users").document(uid)
        val invitation = db.collection("accountInvitations").document(code)
        db.runTransaction<Unit> { tx ->
            val before = tx.get(profile)
            if (before.exists()) {
                if (before.get("invitationId") == code) return@runTransaction
                throw InvitationFailure(Reason.INVALID_CODE)
            }
            val invite = tx.get(invitation).data ?: throw InvitationFailure(Reason.INVALID_CODE)
            val at = FieldValue.serverTimestamp()
            tx.set(profile, mapOf("invitationId" to code, "email" to invite["email"],
                "displayName" to invite["displayName"], "role" to invite["role"],
                "schoolId" to invite["schoolId"], "status" to "ACTIVE", "createdAt" to at, "updatedAt" to at))
            tx.update(invitation, mapOf("redeemedBy" to uid, "redeemedAt" to at))
            Unit
        }.await()
    }
}

private suspend fun <T> invitationOperation(block: suspend () -> T): T = try {
    block()
} catch (_: FirebaseAuthUserCollisionException) {
    throw InvitationFailure(Reason.EXISTING_ACCOUNT)
} catch (_: FirebaseAuthWeakPasswordException) {
    throw InvitationFailure(Reason.WEAK_PASSWORD)
} catch (_: FirebaseNetworkException) {
    throw InvitationFailure(Reason.NETWORK)
} catch (failure: FirebaseFirestoreException) {
    (failure.cause as? InvitationFailure)?.let { throw it }
    throw InvitationFailure(when (failure.code) {
        FirebaseFirestoreException.Code.PERMISSION_DENIED, FirebaseFirestoreException.Code.NOT_FOUND -> Reason.INVALID_CODE
        FirebaseFirestoreException.Code.UNAVAILABLE, FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
        FirebaseFirestoreException.Code.ABORTED -> Reason.NETWORK
        else -> Reason.UNAVAILABLE
    })
}
