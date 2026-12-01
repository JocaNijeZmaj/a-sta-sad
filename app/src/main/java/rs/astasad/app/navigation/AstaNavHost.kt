package rs.astasad.app.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import rs.astasad.app.R
import rs.astasad.app.features.activities.ActivitiesScreen
import rs.astasad.app.features.auth.AuthSession
import rs.astasad.app.features.auth.AuthViewModel
import rs.astasad.app.features.auth.LoginScreen
import rs.astasad.app.features.auth.LogoutState
import rs.astasad.app.features.forum.ForumScreen
import rs.astasad.app.features.profile.ProfileScreen
import rs.astasad.app.ui.components.AstaAppScaffold
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.AstaPlaceholderContent

@Composable
internal fun AstaNavHost(authViewModel: AuthViewModel) {
    val session by authViewModel.session.collectAsStateWithLifecycle()
    when (val currentSession = session) {
        is AuthSession.SignedIn -> key(currentSession.userId) {
            val logout by authViewModel.logout.collectAsStateWithLifecycle()
            SignedInNavHost(logout, authViewModel::signOut)
        }
        else -> AstaAppScaffold(title = null, bottomBar = {}) { modifier ->
            Box(modifier.fillMaxSize()) {
                when (currentSession) {
                    AuthSession.Checking -> AstaPlaceholderContent(
                        title = stringResource(R.string.app_name),
                        description = stringResource(R.string.auth_checking_session)
                    ) { CircularProgressIndicator() }
                    AuthSession.SignedOut -> {
                        val form by authViewModel.loginForm.collectAsStateWithLifecycle()
                        LoginScreen(form, authViewModel::updateEmail, authViewModel::updatePassword, authViewModel::signIn)
                    }
                    is AuthSession.Unavailable -> AstaPlaceholderContent(
                        title = stringResource(R.string.app_name),
                        description = stringResource(R.string.auth_session_unavailable)
                    ) {
                        AstaErrorMessage(stringResource(currentSession.problem.messageId))
                        AstaButton(stringResource(R.string.auth_retry), onClick = authViewModel::retrySession)
                    }
                    is AuthSession.SignedIn -> Unit
                }
            }
        }
    }
}

@Composable
private fun SignedInNavHost(logout: LogoutState, onSignOut: () -> Unit) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val selectedTab = AstaDestination.entries.firstOrNull {
        it.route == backStackEntry?.destination?.route
    }

    val openTab: (AstaDestination) -> Unit = { destination ->
        if (navController.currentDestination?.route != destination.route) {
            navController.navigate(destination.route) {
                popUpTo(AstaDestination.Activities.route)
                launchSingleTop = true
            }
        }
    }

    AstaAppScaffold(
        title = selectedTab?.let { stringResource(it.label) },
        bottomBar = {
            if (selectedTab != null) {
                AstaNavigationBar(selectedTab, openTab)
            }
        }
    ) { modifier ->
        NavHost(
            navController = navController,
            startDestination = AstaDestination.Activities.route,
            modifier = modifier.fillMaxSize()
        ) {
            composable(AstaDestination.Activities.route) { ActivitiesScreen() }
            composable(AstaDestination.Forum.route) { ForumScreen() }
            composable(AstaDestination.Profile.route) { ProfileScreen(logout, onSignOut) }
        }
    }
}

@Composable
private fun AstaNavigationBar(
    selectedTab: AstaDestination,
    onTabSelected: (AstaDestination) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    NavigationBar(containerColor = colors.surface) {
        AstaDestination.entries.forEach { destination ->
            NavigationBarItem(
                selected = destination == selectedTab,
                onClick = { onTabSelected(destination) },
                icon = { Icon(painterResource(destination.icon), contentDescription = null) },
                label = { Text(stringResource(destination.label)) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = colors.primary,
                    selectedTextColor = colors.primary,
                    indicatorColor = colors.primaryContainer
                )
            )
        }
    }
}
