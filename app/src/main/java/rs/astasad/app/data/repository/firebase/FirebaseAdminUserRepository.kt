package rs.astasad.app.data.repository.firebase

import android.content.Context
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import java.security.SecureRandom
import java.time.Instant
import java.util.Locale
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.AdminInvitation
import rs.astasad.app.data.repository.AdminUserAction
import rs.astasad.app.data.repository.AdminUserFailure
import rs.astasad.app.data.repository.AdminUserFailure.Reason
import rs.astasad.app.data.repository.AdminUserPage
import rs.astasad.app.data.repository.AdminUserRepository
import rs.astasad.app.data.repository.ManagedUser
import rs.astasad.app.data.repository.ManagedUserEdit
import rs.astasad.app.data.repository.ProfileObservation

internal class FirebaseAdminUserRepository(context: Context) : AdminUserRepository {
    private val applicationContext = context.applicationContext
    private val app get() = configuredFirebaseApp(applicationContext) ?: throw AdminUserFailure(Reason.CONFIGURATION)
    private val db get() = FirebaseFirestore.getInstance(app)
    private val users get() = db.collection("users")
    override val usesInvitations = true

    override suspend fun listPage(afterUid: String?): AdminUserPage = operation {
        val query = users.orderBy(FieldPath.documentId()).limit(26)
        val documents = (if (afterUid == null) query else query.startAfter(afterUid)).get(Source.SERVER).await().documents
        val page = documents.take(25)
        val profiles = page.mapNotNull { document ->
            (decodeSessionProfile(document.id, document.data) as? ProfileObservation.Verified)?.profile
        }
        AdminUserPage(profiles, page.lastOrNull()?.id?.takeIf { documents.size > 25 }, page.size - profiles.size)
    }

    override suspend fun getUser(uid: String): ManagedUser? = operation {
        checkId(uid)
        val document = users.document(uid).get(Source.SERVER).await()
        if (!document.exists()) return@operation null
        val profile = (decodeSessionProfile(uid, document.data) as? ProfileObservation.Verified)?.profile
            ?: throw AdminUserFailure(Reason.MALFORMED)
        val revision = document.getTimestamp("updatedAt")?.toInstant() ?: throw AdminUserFailure(Reason.MALFORMED)
        val legacy = db.collection("_managedAccountLifecycle").document(uid).get(Source.SERVER).await().getString("state")
        ManagedUser(profile, revision, document.contains("deactivatedAt") || legacy == "REMOVED",
            legacy == "PROVISIONING", authEnabled = null)
    }

    override suspend fun create(email: String, displayName: String, role: UserRole, schoolId: String?): String =
        throw AdminUserFailure(Reason.INVALID)

    override suspend fun invite(email: String, displayName: String, role: UserRole, schoolId: String?): AdminInvitation =
        operation {
            val uid = currentUid()
            val code = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
            val expires = Instant.now().plusSeconds(86_340)
            val doc = db.collection("accountInvitations").document(code)
            val fields = mapOf(
                "email" to email.trim().lowercase(Locale.ROOT), "displayName" to displayName,
                "role" to role.name, "schoolId" to schoolId, "issuerUid" to uid,
                "createdAt" to FieldValue.serverTimestamp(), "expiresAt" to expires.timestamp()
            )
            val saved = withTimeoutOrNull(20_000) { doc.set(fields).await(); true }
            if (saved != true) {
                val receipt = withTimeoutOrNull(8_000) { doc.get(Source.SERVER).await() }
                if (receipt?.exists() != true || receipt.metadata.hasPendingWrites() ||
                    receipt.getString("issuerUid") != uid
                ) throw AdminUserFailure(Reason.NETWORK)
            }
            AdminInvitation(code, expires)
        }

    override suspend fun update(user: ManagedUser, edit: ManagedUserEdit) {
        mutate(user) { before ->
            val fields = mapOf("displayName" to edit.displayName, "phone" to edit.phone,
                "role" to edit.role.name, "schoolId" to edit.schoolId)
            fields.filter { (field, value) -> before[field] != value }
        }
    }

    override suspend fun changeStatus(user: ManagedUser, action: AdminUserAction) {
        mutate(user) { before ->
            if (action == AdminUserAction.DEACTIVATE) mapOf("status" to AccountStatus.BANNED.name,
                "deactivatedAt" to FieldValue.serverTimestamp())
            else {
                val status = if (action == AdminUserAction.BAN) AccountStatus.BANNED.name else AccountStatus.ACTIVE.name
                if (before["status"] == status) emptyMap() else mapOf("status" to status)
            }
        }
    }

    override suspend fun sendOnboarding(user: ManagedUser) {
        throw AdminUserFailure(Reason.INVALID)
    }

    private suspend fun mutate(user: ManagedUser, changes: (Map<String, Any?>) -> Map<String, Any?>) {
        val targetUid = user.profile.id
        checkId(targetUid)
        val actorUid = currentUid()
        if (actorUid == targetUid) throw AdminUserFailure(Reason.ACCESS)
        if (user.deactivated || user.provisioning) throw AdminUserFailure(Reason.DEACTIVATED)
        val firestore = db
        val target = firestore.collection("users").document(targetUid)
        val actor = firestore.collection("users").document(actorUid)
        val witness = firestore.collection("_accountAdmin").document("writes")
        val expected = user.revision.timestamp()
        operation {
            val committed = withTimeoutOrNull(20_000) {
                firestore.runTransaction { tx ->
                    val operator = (decodeSessionProfile(actorUid, tx.get(actor).data) as? ProfileObservation.Verified)?.profile
                    if (operator?.role != UserRole.ADMIN || operator.status != AccountStatus.ACTIVE) {
                        throw AdminUserFailure(Reason.ACCESS)
                    }
                    val row = tx.get(target)
                    val data = row.data ?: throw AdminUserFailure(Reason.MISSING)
                    if (data["updatedAt"] != expected) throw AdminUserFailure(Reason.STALE)
                    val patch = changes(data)
                    if (patch.isNotEmpty()) {
                        val previous = tx.get(witness).get("updatedAt")
                        val at = FieldValue.serverTimestamp()
                        tx.update(target, patch + mapOf("updatedAt" to at, "managedFromUpdatedAt" to expected))
                        tx.set(witness, mapOf("targetUid" to targetUid, "previousUpdatedAt" to previous, "updatedAt" to at))
                    }
                    true
                }.await()
            }
            if (committed != true) throw AdminUserFailure(Reason.NETWORK)
        }
    }

    private fun currentUid(): String = FirebaseAuth.getInstance(app).currentUser?.uid
        ?: throw AdminUserFailure(Reason.ACCESS)

    private fun checkId(uid: String) {
        if (!validCatalogId(uid)) throw AdminUserFailure(Reason.INVALID)
    }

    private suspend fun <T> operation(block: suspend () -> T): T = try {
        block()
    } catch (failure: FirebaseFirestoreException) {
        (failure.cause as? AdminUserFailure)?.let { throw it }
        throw AdminUserFailure(adminUserFailureReason(failure.code.name, null, 0))
    }
}

private fun Instant.timestamp() = Timestamp(epochSecond, nano)

internal fun adminUserFailureReason(status: String, details: String?, httpStatus: Int): Reason = when (details) {
    "STALE_PROFILE" -> Reason.STALE
    "PROGRAM_SCHOOL" -> Reason.PROGRAM_SCHOOL
    "DEACTIVATED" -> Reason.DEACTIVATED
    "PROVISIONING" -> Reason.PROVISIONING
    "AUTH_DISABLED" -> Reason.AUTH_DISABLED
    "AUTH_DISABLE_PENDING" -> Reason.AUTH_DISABLE_PENDING
    else -> when (status) {
        "UNAUTHENTICATED", "PERMISSION_DENIED" -> Reason.ACCESS
        "NOT_FOUND" -> Reason.MISSING
        "INVALID_ARGUMENT" -> Reason.INVALID
        "ALREADY_EXISTS" -> Reason.DUPLICATE
        "UNAVAILABLE", "DEADLINE_EXCEEDED", "ABORTED", "RESOURCE_EXHAUSTED" -> Reason.NETWORK
        else -> when (httpStatus) {
            401, 403 -> Reason.ACCESS
            404 -> Reason.CONFIGURATION
            429, 502, 503, 504 -> Reason.NETWORK
            else -> Reason.UNEXPECTED
        }
    }
}
