package rs.astasad.app.features.activities

import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import rs.astasad.app.R
import rs.astasad.app.data.demo.DemoData
import rs.astasad.app.data.demo.FakeActivityRepository
import rs.astasad.app.data.demo.FakeSchoolRepository
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.ActivityType
import rs.astasad.app.data.model.PromoActivity
import rs.astasad.app.data.model.School
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.ActivityDetails
import rs.astasad.app.data.repository.ActivityFailure
import rs.astasad.app.data.repository.ActivityRepository
import rs.astasad.app.data.repository.SchoolRepository

@OptIn(ExperimentalCoroutinesApi::class)
class ActivityCreateViewModelTest {
    private val selectedSchool = DemoData.schools.first()
    private val knownSchools = FakeSchoolRepository()
    private val schoolLookups = mutableListOf<String>()
    private var schoolReads: suspend (String) -> School? = knownSchools::getSchool
    private val writes = mutableListOf<Pair<ActivityDetails, String?>>()
    private val created = DemoData.publishedActivities.first()
    private var create: suspend () -> PromoActivity = { created }
    private val activities = object : ActivityRepository by FakeActivityRepository() {
        override suspend fun createActivity(details: ActivityDetails, targetSchoolId: String?): PromoActivity {
            writes += details to targetSchoolId
            return create()
        }
    }
    private val schools = object : SchoolRepository by knownSchools {
        override suspend fun getSchool(schoolId: String): School? {
            schoolLookups += schoolId
            return schoolReads(schoolId)
        }
    }
    private val valid = ActivityCreateForm(
        title = " Radionica ", description = " Opis ", type = ActivityType.WORKSHOP,
        startsAt = "12.12.2026. 10:00", endsAt = "12.12.2026. 11:30", location = " Sala ",
        capacity = "12", cost = "150,25"
    )

    @Before fun setup() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test
    fun adminCreatesForASelectedSchoolWithLocalDateTimeAndExactMinorUnits() = runTest {
        val model = model(UserRole.ADMIN)
        runCurrent()
        assertTrue(model.state.value.schoolOptions.contains(selectedSchool))
        model.selectSchool(selectedSchool.id)
        model.submit()
        runCurrent()

        assertEquals(selectedSchool.id, writes.single().second)
        assertEquals(listOf(selectedSchool.id), schoolLookups)
        assertEquals(
            ActivityDetails("Radionica", "Opis", ActivityType.WORKSHOP, Instant.parse("2026-12-12T09:00:00Z"),
                Instant.parse("2026-12-12T10:30:00Z"), "Sala", 12, 15025L),
            writes.single().first
        )
        assertEquals(created.id, model.state.value.createdActivityId)
    }

    @Test
    fun adminCanFindAndCreateForAValidSchoolOutsideThePicker() = runTest {
        val extra = selectedSchool.copy(id = "school-outside-first-page")
        schoolReads = { if (it == extra.id) extra else knownSchools.getSchool(it) }
        val model = model(UserRole.ADMIN)
        runCurrent()
        assertFalse(extra in model.state.value.schoolOptions)
        model.findSchool(extra.id)
        runCurrent()
        assertEquals(extra, model.state.value.school)
        model.submit()
        runCurrent()
        assertEquals(extra.id, writes.single().second)
    }

    @Test
    fun professorCannotChangeSchoolAndRepositoryReceivesTheProfileAssignment() = runTest {
        val model = model(UserRole.PROFESSOR, selectedSchool.id)
        runCurrent()
        val other = DemoData.schools.first { it.id != selectedSchool.id }
        model.selectSchool(other.id)
        model.findSchool(other.id)
        assertEquals(selectedSchool, model.state.value.school)
        assertFalse(model.state.value.canSelectSchool)
        model.submit()
        runCurrent()

        assertEquals(listOf(selectedSchool.id, selectedSchool.id), schoolLookups)
        assertEquals(selectedSchool.id, writes.single().second)
        assertEquals(created.id, model.state.value.createdActivityId)
    }

    @Test
    fun blockedProfilesDoNotLoadSchoolsOrWrite() = runTest {
        val invalid = listOf(
            model(UserRole.STUDENT), model(UserRole.HIGHSCHOOL_STUDENT),
            model(UserRole.ADMIN, status = AccountStatus.BANNED), model(UserRole.PROFESSOR),
            ActivityCreateViewModel(null, activities, schools)
        )
        invalid.forEach {
            assertFalse(it.state.value.canCreate)
            it.submit()
        }
        runCurrent()
        assertTrue(schoolLookups.isEmpty())
        assertTrue(writes.isEmpty())
    }

    @Test
    fun invalidFieldsAndDateRangesDoNotWrite() = runTest {
        val model = model(UserRole.ADMIN)
        runCurrent()
        model.updateForm(ActivityCreateField.START) {
            valid.copy(title = " ", description = "", type = null, startsAt = "31.02.2026. 12:00",
                endsAt = "29.03.2026. 02:30", location = "", capacity = "0", cost = "-1")
        }
        model.submit()
        assertEquals(ActivityCreateField.entries.toSet(), model.state.value.fieldErrors.keys)

        model.selectSchool(selectedSchool.id)
        model.updateForm(ActivityCreateField.START) { valid.copy(endsAt = valid.startsAt) }
        model.submit()
        assertEquals(mapOf(ActivityCreateField.END to R.string.activity_create_end_invalid), model.state.value.fieldErrors)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun deletedSchoolPreventsWriteAndShowsFieldError() = runTest {
        val model = model(UserRole.ADMIN)
        runCurrent()
        model.selectSchool(selectedSchool.id)
        schoolReads = { null }
        model.submit()
        runCurrent()
        assertEquals(R.string.activity_create_school_missing, model.state.value.fieldErrors[ActivityCreateField.SCHOOL])
        assertTrue(writes.isEmpty())
        assertNull(model.state.value.school)
        assertFalse(model.state.value.submitting)
    }

    @Test
    fun duplicateSubmissionsAreBlockedBeforeAndAfterAcknowledgement() = runTest {
        val pending = CompletableDeferred<PromoActivity>()
        create = { pending.await() }
        val model = model(UserRole.ADMIN)
        runCurrent()
        model.selectSchool(selectedSchool.id)
        model.submit()
        model.submit()
        runCurrent()
        assertTrue(model.state.value.submitting)
        assertEquals(1, writes.size)

        pending.complete(created)
        runCurrent()
        model.submit()
        runCurrent()
        assertEquals(1, writes.size)
        assertEquals(created.id, model.state.value.createdActivityId)
    }

    @Test
    fun backendDenialShowsErrorAndConfirmedWriteWithoutReadbackUsesItsId() = runTest {
        val model = model(UserRole.ADMIN)
        runCurrent()
        model.selectSchool(selectedSchool.id)
        create = { throw ActivityFailure(ActivityFailure.Reason.PERMISSION_DENIED) }
        model.submit()
        runCurrent()
        assertEquals(R.string.activity_create_access_error, model.state.value.submitError)
        assertEquals(valid, model.state.value.form)
        assertFalse(model.state.value.busy)

        create = { throw ActivityFailure(ActivityFailure.Reason.CREATED_RESULT_UNAVAILABLE, "confirmed-id") }
        model.submit()
        runCurrent()
        assertEquals("confirmed-id", model.state.value.createdActivityId)
        assertNull(model.state.value.submitError)
        assertEquals(2, writes.size)
    }

    private fun model(
        role: UserRole, schoolId: String? = null, status: AccountStatus = AccountStatus.ACTIVE
    ): ActivityCreateViewModel {
        val profile = UserProfile("fixture", "Demo", "fixture@example.invalid", role, status, Instant.EPOCH, schoolId)
        return ActivityCreateViewModel(profile, activities, schools).also {
            it.updateForm(ActivityCreateField.TITLE) { valid }
        }
    }
}
