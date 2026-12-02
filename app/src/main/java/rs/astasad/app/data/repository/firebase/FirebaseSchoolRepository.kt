package rs.astasad.app.data.repository.firebase

import android.content.Context
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await
import rs.astasad.app.data.model.School
import rs.astasad.app.data.repository.SchoolDetails
import rs.astasad.app.data.repository.SchoolRepository

class FirebaseSchoolRepository(context: Context) : SchoolRepository {
    private val catalog = FirestoreCatalog(context)
    private val schools get() = catalog.db.collection(SCHOOLS)

    override suspend fun listSchools(): List<School> = catalogOperation {
        schools.orderBy("name").orderBy(FieldPath.documentId()).limit(CATALOG_PAGE_SIZE)
            .get(Source.SERVER).await().map { decodeSchool(it.id, it.data) }
    }

    override suspend fun getSchool(schoolId: String): School? {
        requireCatalogId(schoolId)
        return schools.document(schoolId).readCatalog(::decodeSchool)
    }

    override suspend fun createSchool(details: SchoolDetails): School {
        val fields = details.fields()
        val document = schools.document()
        catalogOperation(document.id) { document.set(catalogCreateFields(fields)).await() }
        return document.readConfirmedCreate(::decodeSchool)
    }

    override suspend fun updateSchool(schoolId: String, details: SchoolDetails) {
        requireCatalogId(schoolId)
        val fields = details.fields()
        schools.document(schoolId).updateCatalog(fields)
    }

    override suspend fun deleteSchool(schoolId: String) = catalog.delete(SCHOOLS, schoolId)

    private fun SchoolDetails.fields(): Map<String, Any?> {
        requireCatalogText(name, city, description)
        return mapOf("name" to name, "city" to city, "description" to description, "website" to website)
    }
}
