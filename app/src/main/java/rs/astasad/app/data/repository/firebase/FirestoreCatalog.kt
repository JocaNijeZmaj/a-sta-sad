package rs.astasad.app.data.repository.firebase

import android.content.Context
import com.google.firebase.Timestamp
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.ProfileObservation
import rs.astasad.app.data.repository.CatalogFailure
import rs.astasad.app.data.repository.CatalogFailure.Reason

internal const val CATALOG_PAGE_SIZE = 25L
internal const val SCHOOLS = "schools"
internal const val PROGRAMS = "programs"

internal class FirestoreCatalog(context: Context) {
    private val applicationContext = context.applicationContext

    private fun app(): FirebaseApp =
        configuredFirebaseApp(applicationContext) ?: throw CatalogFailure(Reason.CONFIGURATION_UNAVAILABLE)

    val db: FirebaseFirestore get() = FirebaseFirestore.getInstance(app())

    suspend fun archive(collection: String, id: String) {
        requireCatalogId(id)
        val app = app()
        val uid = FirebaseAuth.getInstance(app).currentUser?.uid ?: throw CatalogFailure(Reason.UNAUTHENTICATED, id)
        val firestore = FirebaseFirestore.getInstance(app)
        val profile = firestore.collection("users").document(uid)
        val document = firestore.collection(collection).document(id)
        val revision = catalogOperation(id) {
            withTimeoutOrNull(15_000) {
                profile.get(Source.SERVER).await().requireCatalogAdmin(uid, id)
                document.get(Source.SERVER).await().catalogRevision()
            } ?: throw CatalogFailure(Reason.UNAVAILABLE, id)
        }
        try {
            val result = withTimeoutOrNull(20_000) {
                catalogOperation(id) {
                    firestore.runTransaction { transaction ->
                        transaction.get(profile).requireCatalogAdmin(uid, id)
                        val current = transaction.get(document)
                        val currentRevision = current.catalogRevision()
                        if (current.get("archivedAt") == currentRevision &&
                            current.get("archivedFromUpdatedAt") is Timestamp
                        ) return@runTransaction true
                        if (currentRevision != revision) throw CatalogFailure(Reason.STALE_REVISION, id)
                        transaction.update(document, mapOf(
                            "archivedAt" to FieldValue.serverTimestamp(),
                            "archivedFromUpdatedAt" to revision,
                            "updatedAt" to FieldValue.serverTimestamp()
                        ))
                        true
                    }.await()
                }
            }
            if (result != true) throw CatalogFailure(Reason.UNAVAILABLE, id)
        } catch (failure: CatalogFailure) {
            if (failure.reason !in setOf(Reason.UNAVAILABLE, Reason.UNEXPECTED) ||
                !document.hasArchiveReceipt(revision)
            ) throw failure
        }
    }
}

private fun DocumentSnapshot.requireCatalogAdmin(uid: String, targetId: String) {
    val profile = (decodeSessionProfile(uid, data) as? ProfileObservation.Verified)?.profile
    if (metadata.hasPendingWrites() || profile?.role != UserRole.ADMIN || profile.status != AccountStatus.ACTIVE) {
        throw CatalogFailure(Reason.PERMISSION_DENIED, targetId)
    }
}

private fun DocumentSnapshot.catalogRevision(): Timestamp {
    if (!exists()) throw CatalogFailure(Reason.NOT_FOUND, id)
    if (metadata.hasPendingWrites()) throw CatalogFailure(Reason.UNAVAILABLE, id)
    return get("updatedAt") as? Timestamp ?: throw CatalogFailure(Reason.MALFORMED_DOCUMENT, id)
}

private suspend fun DocumentReference.hasArchiveReceipt(revision: Timestamp): Boolean = try {
    withTimeoutOrNull(10_000) {
        catalogOperation(id) {
            val current = get(Source.SERVER).await()
            !current.metadata.hasPendingWrites() && catalogArchiveReceiptMatches(current.data.orEmpty(), revision)
        }
    } == true
} catch (_: CatalogFailure) {
    false
}

/** Legacy rows omit archive fields. Walk the ordered query so archives do not consume the active page limit. */
internal suspend fun <T> Query.listActiveCatalog(decode: (String, Map<String, Any?>) -> T): List<T> {
    val active = mutableListOf<T>()
    var cursor: DocumentSnapshot? = null
    do {
        val query = cursor?.let { startAfter(it) } ?: this
        val page = query.limit(CATALOG_PAGE_SIZE).get(Source.SERVER).await().documents
        for (document in page) {
            if (document.contains("archivedAt") || document.contains("archivedFromUpdatedAt")) continue
            active.add(decode(document.id, document.data ?: throw CatalogFailure(Reason.MALFORMED_DOCUMENT, document.id)))
            if (active.size == CATALOG_PAGE_SIZE.toInt()) return active
        }
        cursor = page.lastOrNull()
    } while (page.size == CATALOG_PAGE_SIZE.toInt())
    return active
}

internal suspend fun <T> DocumentReference.readCatalog(decode: (String, Map<String, Any?>) -> T): T? =
    catalogOperation(id) {
        val snapshot = get(Source.SERVER).await()
        if (!snapshot.exists()) null
        else decode(id, snapshot.data ?: throw CatalogFailure(Reason.MALFORMED_DOCUMENT, id))
    }

internal fun catalogCreateFields(details: Map<String, Any?>): Map<String, Any?> =
    details + mapOf("createdAt" to FieldValue.serverTimestamp(), "updatedAt" to FieldValue.serverTimestamp())

internal suspend fun <T : Any> DocumentReference.readConfirmedCreate(decode: (String, Map<String, Any?>) -> T): T {
    val created = try {
        readCatalog(decode)
    } catch (_: CatalogFailure) {
        null
    }
    return created ?: throw CatalogFailure(Reason.CREATED_RESULT_UNAVAILABLE, id)
}

internal suspend fun DocumentReference.updateCatalog(details: Map<String, Any?>) {
    val found = catalogOperation(id) {
        firestore.runTransaction { transaction ->
            val current = transaction.get(this)
            if (!current.exists()) return@runTransaction false
            if (current.contains("archivedAt") || current.contains("archivedFromUpdatedAt")) throw CatalogFailure(Reason.ARCHIVED, id)
            if (details.any { (field, value) -> current.get(field) != value }) {
                transaction.update(this, details + ("updatedAt" to FieldValue.serverTimestamp()))
            }
            true
        }.await()
    }
    if (!found) throw CatalogFailure(Reason.NOT_FOUND, id)
}

internal suspend fun <T> catalogOperation(documentId: String? = null, operation: suspend () -> T): T =
    try {
        operation()
    } catch (failure: FirebaseFirestoreException) {
        (failure.cause as? CatalogFailure)?.let { throw it }
        throw CatalogFailure(firestoreFailureReason(failure.code.name), documentId)
    }

internal fun firestoreFailureReason(code: String): Reason = when (code) {
    "PERMISSION_DENIED" -> Reason.PERMISSION_DENIED
    "UNAUTHENTICATED" -> Reason.UNAUTHENTICATED
    "NOT_FOUND" -> Reason.NOT_FOUND
    "INVALID_ARGUMENT" -> Reason.INVALID_INPUT
    "ABORTED", "DEADLINE_EXCEEDED", "RESOURCE_EXHAUSTED", "UNAVAILABLE" -> Reason.UNAVAILABLE
    else -> Reason.UNEXPECTED
}
