package rs.astasad.app.features.admin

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
import rs.astasad.app.data.demo.FakeSchoolRepository
import rs.astasad.app.data.model.AccountStatus
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.repository.AdminInvitation
import rs.astasad.app.data.repository.AdminUserAction
import rs.astasad.app.data.repository.AdminUserFailure
import rs.astasad.app.data.repository.AdminUserPage
import rs.astasad.app.data.repository.AdminUserRepository
import rs.astasad.app.data.repository.ManagedUser
import rs.astasad.app.data.repository.ManagedUserEdit

@OptIn(ExperimentalCoroutinesApi::class)
class AdminUsersViewModelTest {
    private val student = UserProfile(
        "student", "Lokalni student", "student@example.invalid", UserRole.STUDENT, AccountStatus.ACTIVE, Instant.EPOCH
    )
    private val professor = student.copy(
        id = "professor", displayName = "Lokalni profesor", email = "prof@example.invalid",
        role = UserRole.PROFESSOR, status = AccountStatus.BANNED
    )
    private val schools = FakeSchoolRepository()
    private val service = Repository()

    @Before fun setup() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun tearDown() { Dispatchers.resetMain() }

    @Test
    fun listsPagesAndCombinesNameEmailRoleAndStatusFilters() = runTest {
        val vm = AdminUsersViewModel(service, schools)
        runCurrent()
        assertEquals(listOf(student), vm.state.value.matchingUsers)
        assertTrue(vm.state.value.hasMore)
        vm.search(" PROF@ ")
        vm.filterRole(UserRole.PROFESSOR)
        vm.filterStatus(AccountStatus.BANNED)
        assertTrue(vm.state.value.matchingUsers.isEmpty())
        vm.loadMore()
        runCurrent()
        assertEquals(listOf(null, "student"), service.cursors)
        assertEquals(listOf(professor), vm.state.value.matchingUsers)
        assertFalse(vm.state.value.hasMore)
    }

    @Test
    fun creationValidatesProfessorSchoolBlocksDuplicatesAndReturnsUid() = runTest {
        val vm = editor()
        vm.change(AdminUserField.NAME) { AdminUserForm(" Ime ", "new@example.invalid", UserRole.PROFESSOR) }
        vm.save()
        assertEquals(R.string.admin_users_school_required, vm.state.value.fields[AdminUserField.SCHOOL])
        vm.change(AdminUserField.SCHOOL) { it.copy(schoolId = "school") }
        val pending = CompletableDeferred<String>()
        service.createResult = { pending.await() }
        vm.save()
        vm.save()
        runCurrent()
        assertTrue(vm.state.value.busy)
        assertEquals(listOf(UserRole.PROFESSOR), service.creates)
        pending.complete("new-user")
        runCurrent()
        assertEquals("new-user", vm.state.value.createdUid)
        assertFalse(vm.state.value.canEdit)
    }

    @Test
    fun invitationRemainsPendingWithoutCreatingOrOpeningAnAccount() = runTest {
        val pending = AdminInvitation("a".repeat(64), Instant.EPOCH.plusSeconds(3600))
        val calls = mutableListOf<String>()
        val repository = object : AdminUserRepository by service {
            override val usesInvitations = true

            override suspend fun invite(email: String, displayName: String, role: UserRole, schoolId: String?): AdminInvitation {
                calls.add(email)
                return pending
            }
        }
        val vm = AdminUserEditorViewModel(null, "admin", repository, schools)
        vm.change(AdminUserField.NAME) { AdminUserForm("Pozvani", "invited@example.invalid", UserRole.STUDENT) }
        vm.save()
        vm.save()
        runCurrent()
        assertEquals(listOf("invited@example.invalid"), calls)
        assertEquals(pending, vm.state.value.invitation)
        assertNull(vm.state.value.createdUid)
        assertTrue(service.creates.isEmpty())
        assertFalse(vm.state.value.canEdit)
    }

    @Test
    fun selfActionsAreBlockedAndStaleEditRequiresReload() = runTest {
        val self = AdminUserEditorViewModel(student.id, student.id, service, schools)
        runCurrent()
        self.status(AdminUserAction.BAN)
        self.save()
        assertTrue(service.actions.isEmpty())
        assertTrue(service.edits.isEmpty())

        val vm = editor(student.id)
        runCurrent()
        vm.change(AdminUserField.NAME) { it.copy(name = "Novo ime") }
        service.updateFailure = AdminUserFailure(AdminUserFailure.Reason.STALE)
        vm.save()
        runCurrent()
        assertEquals(R.string.admin_users_stale, vm.state.value.error)
        assertTrue(vm.state.value.stale)
        vm.status(AdminUserAction.BAN)
        assertTrue(service.actions.isEmpty())
        vm.reload()
        runCurrent()
        assertFalse(vm.state.value.stale)
        assertEquals(student.displayName, vm.state.value.form.name)
    }

    @Test
    fun banReactivateAndDeactivationReloadTheConfirmedAccount() = runTest {
        val vm = editor(student.id)
        runCurrent()
        vm.sendOnboarding()
        runCurrent()
        assertEquals(R.string.admin_users_invite_sent, vm.state.value.notice)
        assertEquals(1, service.invites)
        vm.status(AdminUserAction.BAN)
        runCurrent()
        assertEquals(AccountStatus.BANNED, vm.state.value.user?.profile?.status)
        assertEquals(R.string.admin_users_banned_success, vm.state.value.notice)
        vm.status(AdminUserAction.REACTIVATE)
        runCurrent()
        assertEquals(AccountStatus.ACTIVE, vm.state.value.user?.profile?.status)
        vm.status(AdminUserAction.DEACTIVATE)
        runCurrent()
        assertTrue(vm.state.value.user?.deactivated == true)
        assertEquals(R.string.admin_users_removed, vm.state.value.notice)
        vm.status(AdminUserAction.REACTIVATE)
        vm.sendOnboarding()
        assertEquals(3, service.actions.size)
        assertEquals(1, service.invites)
    }

    @Test
    fun uncertainAuthDisableReloadsTombstoneAndAllowsSafeRetry() = runTest {
        val vm = editor(student.id)
        runCurrent()
        service.failDisable = true
        vm.status(AdminUserAction.DEACTIVATE)
        runCurrent()
        assertEquals(R.string.admin_users_disable_pending, vm.state.value.error)
        assertTrue(vm.state.value.user?.authEnabled == true)
        assertTrue(vm.state.value.user?.deactivated == true)
        assertNull(vm.state.value.notice)
        service.failDisable = false
        vm.status(AdminUserAction.DEACTIVATE)
        runCurrent()
        assertTrue(vm.state.value.user?.authEnabled == false)
        assertEquals(R.string.admin_users_removed, vm.state.value.notice)
    }

    private fun editor(uid: String? = null) = AdminUserEditorViewModel(uid, "admin", service, schools)

    private inner class Repository : AdminUserRepository {
        val cursors = mutableListOf<String?>()
        val creates = mutableListOf<UserRole>()
        val edits = mutableListOf<ManagedUserEdit>()
        val actions = mutableListOf<AdminUserAction>()
        var invites = 0
        var updateFailure: AdminUserFailure? = null
        var failDisable = false
        var createResult: suspend () -> String = { "new-user" }
        private var current = ManagedUser(student, Instant.EPOCH, deactivated = false, provisioning = false, authEnabled = true)

        override suspend fun listPage(afterUid: String?): AdminUserPage {
            cursors += afterUid
            return if (afterUid == null) AdminUserPage(listOf(student), "student") else AdminUserPage(listOf(professor), null)
        }
        override suspend fun getUser(uid: String) = current.takeIf { it.profile.id == uid }
        override suspend fun create(email: String, displayName: String, role: UserRole, schoolId: String?): String {
            creates += role
            return createResult()
        }
        override suspend fun update(user: ManagedUser, edit: ManagedUserEdit) {
            updateFailure?.let { throw it }
            edits += edit
        }
        override suspend fun changeStatus(user: ManagedUser, action: AdminUserAction) {
            actions += action
            current = current.copy(
                profile = current.profile.copy(
                    status = if (action == AdminUserAction.REACTIVATE) AccountStatus.ACTIVE else AccountStatus.BANNED
                ),
                deactivated = action == AdminUserAction.DEACTIVATE,
                authEnabled = action != AdminUserAction.DEACTIVATE || failDisable
            )
            if (action == AdminUserAction.DEACTIVATE && failDisable) {
                throw AdminUserFailure(AdminUserFailure.Reason.AUTH_DISABLE_PENDING)
            }
        }
        override suspend fun sendOnboarding(user: ManagedUser) { invites++ }
    }
}
