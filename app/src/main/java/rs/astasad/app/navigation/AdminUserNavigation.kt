package rs.astasad.app.navigation

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.navArgument
import rs.astasad.app.data.repository.AdminUserRepository
import rs.astasad.app.data.repository.SchoolRepository
import rs.astasad.app.features.admin.AdminUserEditorScreen
import rs.astasad.app.features.admin.AdminUserEditorViewModel
import rs.astasad.app.features.admin.AdminUsersScreen
import rs.astasad.app.features.admin.AdminUsersViewModel

internal const val ADMIN_USERS_ROUTE = "admin-users"
internal const val ADMIN_USER_ROUTE = "admin-user/{userId}?created={created}"
private const val NEW_USER = "new"
private const val REFRESH_USERS = "refreshUsers"

internal class AdminUserTools(
    private val repository: AdminUserRepository,
    private val schools: SchoolRepository
) {
    val usesInvitations get() = repository.usesInvitations

    fun list(entry: NavBackStackEntry): AdminUsersViewModel {
        val factory = viewModelFactory { initializer { AdminUsersViewModel(repository, schools) } }
        return ViewModelProvider(entry, factory)[AdminUsersViewModel::class.java]
    }

    fun editor(entry: NavBackStackEntry, adminUid: String): AdminUserEditorViewModel {
        val uid = checkNotNull(entry.arguments?.getString("userId")).takeUnless { it == NEW_USER }?.removePrefix("id-")
        val created = entry.arguments?.getBoolean("created") == true
        val factory = viewModelFactory { initializer { AdminUserEditorViewModel(uid, adminUid, repository, schools, created) } }
        return ViewModelProvider(entry, factory)[AdminUserEditorViewModel::class.java]
    }
}

internal fun NavBackStackEntry.isNewAdminUser() = arguments?.getString("userId") == NEW_USER

internal fun NavGraphBuilder.adminUserScreens(nav: NavHostController, adminUid: String, tools: AdminUserTools) {
    composable(ADMIN_USERS_ROUTE) { entry ->
        val model = remember(entry) { tools.list(entry) }
        val state by model.state.collectAsStateWithLifecycle()
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME, lifecycleOwner = entry) {
            if (entry.savedStateHandle.remove<Boolean>(REFRESH_USERS) == true) model.refresh()
        }
        AdminUsersScreen(
            state, model::search, model::filterRole, model::filterStatus, model::loadMore,
            onCreate = {
                if (nav.currentBackStackEntry == entry) nav.navigate("admin-user/$NEW_USER")
            },
            usesInvitations = tools.usesInvitations,
            onOpen = { uid ->
                if (nav.currentBackStackEntry == entry) nav.navigate(userRoute(uid))
            }
        )
    }
    composable(
        ADMIN_USER_ROUTE,
        arguments = listOf(
            navArgument("userId") { type = NavType.StringType },
            navArgument("created") {
                type = NavType.BoolType
                defaultValue = false
            }
        )
    ) { entry ->
        val model = remember(entry) { tools.editor(entry, adminUid) }
        val state by model.state.collectAsStateWithLifecycle()
        BackHandler(enabled = state.busy || state.createdUid != null) { }
        LaunchedEffect(state.createdUid, state.revisionCount) {
            if (nav.currentBackStackEntry != entry) return@LaunchedEffect
            val uid = state.createdUid
            if (uid != null || state.revisionCount > 0) {
                nav.getBackStackEntry(ADMIN_USERS_ROUTE).savedStateHandle[REFRESH_USERS] = true
            }
            if (uid != null) {
                nav.navigate(userRoute(uid) + "?created=true") {
                    popUpTo(ADMIN_USER_ROUTE) { inclusive = true }
                }
            }
        }
        AdminUserEditorScreen(state, model::change, model::save, model::reload, model::status, model::sendOnboarding)
    }
}

private fun userRoute(uid: String) = "admin-user/id-${Uri.encode(uid)}"
