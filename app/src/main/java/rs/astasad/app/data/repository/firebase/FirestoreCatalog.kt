package rs.astasad.app.data.repository.firebase

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await
import rs.astasad.app.data.repository.CatalogFailure
import rs.astasad.app.data.repository.CatalogFailure.Reason

internal const val CATALOG_PAGE_SIZE = 25L
internal const val SCHOOLS = "schools"
internal const val PROGRAMS = "programs"

internal class FirestoreCatalog(context: Context) {
    private val applicationContext = context.applicationContext

    private fun app(): FirebaseApp =
        FirebaseApp.initializeApp(applicationContext) ?: throw CatalogFailure(Reason.CONFIGURATION_UNAVAILABLE)

    val db: FirebaseFirestore get() = FirebaseFirestore.getInstance(app())

    suspend fun delete(collection: String, id: String) {
        requireCatalogId(id)
        deleteCatalogEntry(collection, id, ::app)
    }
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
