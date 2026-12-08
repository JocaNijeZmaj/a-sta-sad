package rs.astasad.app.data.repository.firebase

import android.content.Context
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await
import rs.astasad.app.data.model.Program
import rs.astasad.app.data.repository.CatalogFailure
import rs.astasad.app.data.repository.CatalogFailure.Reason
import rs.astasad.app.data.repository.ProgramRepository

class FirebaseProgramRepository(context: Context) : ProgramRepository {
    private val catalog = FirestoreCatalog(context)
    private val programs get() = catalog.db.collection(PROGRAMS)

    override suspend fun listPrograms(schoolId: String): List<Program> {
        requireCatalogId(schoolId)
        return catalogOperation {
            val parent = catalog.db.collection(SCHOOLS).document(schoolId).get(Source.SERVER).await()
            if (!parent.exists() || parent.contains("archivedAt") || parent.contains("archivedFromUpdatedAt")) emptyList()
            else programs.whereEqualTo("schoolId", schoolId)
                .orderBy("title").orderBy(FieldPath.documentId()).listActiveCatalog(::decodeProgram)
        }
    }

    override suspend fun getProgram(programId: String): Program? {
        requireCatalogId(programId)
        return programs.document(programId).readCatalog(::decodeProgram)
    }

    override suspend fun createProgram(schoolId: String, title: String, description: String): Program {
        requireCatalogId(schoolId)
        requireCatalogText(title, description)
        val db = catalog.db
        val document = db.collection(PROGRAMS).document()
        val school = db.collection(SCHOOLS).document(schoolId)
        val fields = catalogCreateFields(mapOf("schoolId" to schoolId, "title" to title, "description" to description))
        val created = catalogOperation(document.id) {
            db.runTransaction { transaction ->
                val parent = transaction.get(school)
                if (!parent.exists() || parent.contains("archivedAt") || parent.contains("archivedFromUpdatedAt")) {
                    return@runTransaction false
                }
                transaction.set(document, fields)
                true
            }.await()
        }
        if (!created) throw CatalogFailure(Reason.INVALID_SCHOOL_REFERENCE, schoolId)
        return document.readConfirmedCreate(::decodeProgram)
    }

    override suspend fun updateProgram(programId: String, title: String, description: String) {
        requireCatalogId(programId)
        requireCatalogText(title, description)
        programs.document(programId).updateCatalog(mapOf("title" to title, "description" to description))
    }

    override suspend fun deleteProgram(programId: String) = catalog.archive(PROGRAMS, programId)
}
