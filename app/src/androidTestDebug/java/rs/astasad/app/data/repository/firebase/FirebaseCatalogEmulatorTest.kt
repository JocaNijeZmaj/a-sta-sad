package rs.astasad.app.data.repository.firebase

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import rs.astasad.app.FirebaseDevApplication
import rs.astasad.app.data.model.Program
import rs.astasad.app.data.model.School
import rs.astasad.app.data.repository.CatalogFailure
import rs.astasad.app.data.repository.CatalogFailure.Reason
import rs.astasad.app.data.repository.SchoolDetails

@RunWith(AndroidJUnit4::class)
class FirebaseCatalogEmulatorTest {
    @Test
    fun seededReadsAndAuthorizedWritesUseTheLocalEmulators() = runBlocking {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("fb10CatalogEmulator") == "true")
        val password = checkNotNull(arguments.getString("fb10SeedPassword")) { "Supply the local FB-05 seed password" }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(context.applicationContext is FirebaseDevApplication)
        assertEquals("a-sta-sad-dev", FirebaseApp.getInstance().options.projectId)

        val auth = FirebaseAuthRepository(context)
        val schools = FirebaseSchoolRepository(context)
        val programs = FirebaseProgramRepository(context)
        val unique = UUID.randomUUID().toString()
        val details = SchoolDetails("School $unique", "Example City", "Disposable emulator fixture", "https://example.invalid")

        try {
            withTimeout(90_000) {
                auth.signIn("fb05-student-01@example.invalid", password)
                val seededSchools = schools.listSchools()
                assertEquals(seededSchools.sortedWith(compareBy(School::name, School::id)), seededSchools)
                assertEquals((1..3).map { "fb05-school-0$it" }.toSet(), seededSchools.map(School::id).toSet())
                for (school in seededSchools) {
                    assertEquals(school, schools.getSchool(school.id))
                    val list = programs.listPrograms(school.id)
                    assertEquals(2, list.size)
                    assertEquals(list.sortedWith(compareBy(Program::title, Program::id)), list)
                    for (program in list) {
                        assertEquals(school.id, program.schoolId)
                        assertEquals(program, programs.getProgram(program.id))
                    }
                }
                assertNull(schools.getSchool(unique))
                assertNull(programs.getProgram(unique))
                assertTrue(programs.listPrograms(unique).isEmpty())
                expect(Reason.PERMISSION_DENIED) { schools.createSchool(details) }
                expect(Reason.PERMISSION_DENIED) { schools.updateSchool("fb05-school-01", details) }
                expect(Reason.PERMISSION_DENIED) { programs.createProgram("fb05-school-01", "Denied", "Denied") }
                expect(Reason.PERMISSION_DENIED) { programs.updateProgram("fb05-program-01", "Denied", "Denied") }
                expect(Reason.PERMISSION_DENIED) { schools.deleteSchool("fb05-school-01") }
                expect(Reason.PERMISSION_DENIED) { programs.deleteProgram("fb05-program-01") }

                auth.signIn("fb05-admin-01@example.invalid", password)
                expect(Reason.INVALID_SCHOOL_REFERENCE) { programs.createProgram(unique, "Program", "Missing school") }
                expect(Reason.NOT_FOUND) { schools.updateSchool(unique, details) }
                expect(Reason.NOT_FOUND) { programs.deleteProgram(unique) }
                val school = schools.createSchool(details)
                try {
                    assertEquals(school.createdAt, school.updatedAt)
                    schools.updateSchool(school.id, details.copy(city = "New City", website = null))
                    val edited = checkNotNull(schools.getSchool(school.id))
                    assertEquals(school.createdAt, edited.createdAt)
                    assertEquals("New City", edited.city)
                    assertNull(edited.website)
                    schools.updateSchool(school.id, details.copy(city = "New City", website = null))
                    assertEquals(edited.updatedAt, schools.getSchool(school.id)?.updatedAt)

                    val program = programs.createProgram(school.id, "Program", "Example")
                    try {
                        assertEquals(program.createdAt, program.updatedAt)
                        programs.updateProgram(program.id, "Updated", "New description")
                        val editedProgram = checkNotNull(programs.getProgram(program.id))
                        assertEquals(school.id, editedProgram.schoolId)
                        assertEquals(program.createdAt, editedProgram.createdAt)
                        assertEquals("Updated", editedProgram.title)
                        schools.deleteSchool(school.id)
                        val archived = checkNotNull(schools.getSchool(school.id))
                        assertTrue(archived.archivedAt != null)
                        assertEquals(school.createdAt, archived.createdAt)
                        assertTrue(schools.listSchools().none { it.id == school.id })
                        assertTrue(programs.listPrograms(school.id).isEmpty())
                        assertEquals(editedProgram, programs.getProgram(program.id))
                        expect(Reason.INVALID_SCHOOL_REFERENCE) {
                            programs.createProgram(school.id, "Denied", "Archived school")
                        }
                        schools.deleteSchool(school.id)
                        assertEquals(archived, schools.getSchool(school.id))
                    } finally {
                        programs.deleteProgram(program.id)
                    }
                    val archivedProgram = checkNotNull(programs.getProgram(program.id))
                    assertTrue(archivedProgram.archivedAt != null)
                    assertEquals(program.createdAt, archivedProgram.createdAt)
                    expect(Reason.ARCHIVED) { programs.updateProgram(program.id, "Denied", "Archived program") }
                } finally {
                    schools.deleteSchool(school.id)
                }
                assertTrue(schools.getSchool(school.id)?.archivedAt != null)
            }
        } finally {
            auth.signOut()
        }
    }

    private suspend fun expect(reason: Reason, operation: suspend () -> Unit) {
        try {
            operation()
            throw AssertionError("Expected catalog failure $reason")
        } catch (failure: CatalogFailure) {
            assertEquals(reason, failure.reason)
        }
    }
}
