package rs.astasad.app.navigation

import android.net.Uri
import androidx.activity.compose.BackHandler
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import rs.astasad.app.R
import rs.astasad.app.data.model.ActivityStatus
import rs.astasad.app.data.model.UserRole
import rs.astasad.app.data.model.canCreateActivity
import rs.astasad.app.data.model.canManageOwnEnrollments
import rs.astasad.app.data.model.UserProfile
import rs.astasad.app.features.activities.ActivityCreateScreen
import rs.astasad.app.features.activities.ActivityCreateViewModel
import rs.astasad.app.features.activities.ActivityDetailScreen
import rs.astasad.app.features.activities.ActivityDetailViewModel
import rs.astasad.app.features.activities.enrollmentPanel
import rs.astasad.app.features.activities.MyEnrollmentsScreen
import rs.astasad.app.features.activities.MyEnrollmentsViewModel
import rs.astasad.app.features.activities.ParticipantManagementScreen
import rs.astasad.app.features.activities.ParticipantManagementViewModel
import rs.astasad.app.features.activities.ActivitiesScreen
import rs.astasad.app.features.activities.ActivityFeedViewModel
import rs.astasad.app.features.activities.ActivityEditResult
import rs.astasad.app.features.activities.ActivityEditScreen
import rs.astasad.app.features.activities.ActivityEditViewModel
import rs.astasad.app.features.activities.ActivityManagementScreen
import rs.astasad.app.features.activities.ActivityManagementViewModel
import rs.astasad.app.features.admin.AdminDashboardScreen
import rs.astasad.app.features.admin.CatalogArchiveDialog
import rs.astasad.app.features.admin.CatalogArchiveViewModel
import rs.astasad.app.features.auth.AuthSession
import rs.astasad.app.features.auth.AuthViewModel
import rs.astasad.app.features.auth.LoginScreen
import rs.astasad.app.features.auth.InvitationRegistrationViewModel
import rs.astasad.app.features.auth.InvitationRedemption
import rs.astasad.app.features.auth.InvitationSignUp
import rs.astasad.app.features.auth.LogoutState
import rs.astasad.app.features.auth.ProfileSessionScreen
import rs.astasad.app.features.auth.ProfileSessionViewModel
import rs.astasad.app.features.auth.ProfileState
import rs.astasad.app.features.forum.CreateQuestionScreen
import rs.astasad.app.features.forum.ForumScreen
import rs.astasad.app.features.forum.ForumViewModel
import rs.astasad.app.features.forum.QuestionDetailScreen
import rs.astasad.app.features.forum.QuestionDetailViewModel
import rs.astasad.app.features.highschool.HighSchoolDashboardScreen
import rs.astasad.app.features.profile.ProfileScreen
import rs.astasad.app.features.professor.ProfessorDashboardScreen
import rs.astasad.app.features.student.StudentDashboardScreen
import rs.astasad.app.ui.components.AstaAppScaffold
import rs.astasad.app.ui.components.AstaButton
import rs.astasad.app.ui.components.AstaErrorMessage
import rs.astasad.app.ui.components.AstaPlaceholderContent

@Composable
internal fun AstaNavHost(
    authViewModel: AuthViewModel,
    profileViewModel: ProfileSessionViewModel,
    activityFeedFactory: ViewModelProvider.Factory,
    createActivityDetail: (String, UserProfile) -> ActivityDetailViewModel,
    createActivityForm: (UserProfile) -> ActivityCreateViewModel,
    editActivityForm: (String, UserProfile) -> ActivityEditViewModel,
    manageActivities: (UserProfile, ActivityStatus) -> ActivityManagementViewModel,
    createForum: (UserProfile) -> ForumViewModel,
    createQuestionDetail: (String, UserProfile) -> QuestionDetailViewModel,
    adminUsers: AdminUserTools? = null,
    createMyEnrollments: ((UserProfile) -> MyEnrollmentsViewModel)? = null,
    createRoster: ((String, UserProfile) -> ParticipantManagementViewModel)? = null,
    createCatalogArchive: (() -> CatalogArchiveViewModel)? = null,
    invitationRegistration: InvitationRegistrationViewModel? = null
) {
    val session by authViewModel.session.collectAsStateWithLifecycle()
    var signingUp by remember { mutableStateOf(false) }
    LaunchedEffect(session) {
        if (session != AuthSession.SignedOut) signingUp = false
        else invitationRegistration?.clear()
    }
    when (val currentSession = session) {
        is AuthSession.SignedIn -> {
            val profileSession by profileViewModel.session.collectAsStateWithLifecycle()
            val logout by authViewModel.logout.collectAsStateWithLifecycle()
            val state = profileSession?.takeIf { it.userId == currentSession.userId }?.state
                ?: ProfileState.Loading
            if (state is ProfileState.Active) {
                val profile = state.profile
                key(profile.id, profile.role, profile.schoolId) {
                    SignedInNavHost(
                        profile, logout, authViewModel::signOut, activityFeedFactory, createActivityDetail,
                        createActivityForm, editActivityForm, manageActivities, createForum, createQuestionDetail, adminUsers, createMyEnrollments, createRoster, createCatalogArchive
                    )
                }
            } else {
                AstaAppScaffold(title = null, bottomBar = {}) { modifier ->
                    Box(modifier.fillMaxSize()) {
                        ProfileSessionScreen(
                            state, logout, profileViewModel::retryProfile, authViewModel::signOut,
                            invitation = invitationRegistration?.let { model ->
                                { InvitationRedemption(model, currentSession.userId) }
                            }
                        )
                    }
                }
            }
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
                        if (signingUp && invitationRegistration != null) {
                            InvitationSignUp(invitationRegistration, onBack = { signingUp = false })
                        } else {
                            LoginScreen(
                                form, authViewModel::updateEmail, authViewModel::updatePassword, authViewModel::signIn,
                                onInvitation = invitationRegistration?.let { { signingUp = true } }
                            )
                        }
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
private fun SignedInNavHost(
    profile: UserProfile,
    logout: LogoutState,
    onSignOut: () -> Unit,
    activityFeedFactory: ViewModelProvider.Factory,
    createActivityDetail: (String, UserProfile) -> ActivityDetailViewModel,
    createActivityForm: (UserProfile) -> ActivityCreateViewModel,
    editActivityForm: (String, UserProfile) -> ActivityEditViewModel,
    manageActivities: (UserProfile, ActivityStatus) -> ActivityManagementViewModel,
    createForum: (UserProfile) -> ForumViewModel,
    createQuestionDetail: (String, UserProfile) -> QuestionDetailViewModel,
    adminUsers: AdminUserTools?,
    createMyEnrollments: ((UserProfile) -> MyEnrollmentsViewModel)?,
    createRoster: ((String, UserProfile) -> ParticipantManagementViewModel)?,
    createCatalogArchive: (() -> CatalogArchiveViewModel)?
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val selectedTab = AstaDestination.entries.firstOrNull {
        it.route == backStackEntry?.destination?.route
    }
    val currentRoute = backStackEntry?.destination?.route
    val userTools = adminUsers?.takeIf { profile.role == UserRole.ADMIN }
    val showingUsers = currentRoute == ADMIN_USERS_ROUTE
    val userEntry = backStackEntry?.takeIf { currentRoute == ADMIN_USER_ROUTE }
    val userBusy = if (userEntry != null && userTools != null) {
        val editor = remember(userEntry) { userTools.editor(userEntry, profile.id) }
        val state by editor.state.collectAsStateWithLifecycle()
        state.busy || state.createdUid != null
    } else false
    val openUsers: (() -> Unit)? = if (userTools == null) null else ({
        if (navController.currentDestination?.route == AstaDestination.Dashboard.route) {
            navController.navigate(ADMIN_USERS_ROUTE)
        }
    })
    val activityDetailEntry = backStackEntry?.takeIf { it.destination.route == ACTIVITY_DETAIL_ROUTE }
    fun activityDetailModel(entry: NavBackStackEntry): ActivityDetailViewModel {
        val factory = viewModelFactory { initializer { createActivityDetail(entry.activityId(), profile) } }
        return ViewModelProvider(entry, factory)[ActivityDetailViewModel::class.java]
    }
    val detailModel = if (activityDetailEntry == null) null else remember(activityDetailEntry) {
        activityDetailModel(activityDetailEntry)
    }
    val activityDetailBusy = detailModel?.state?.collectAsStateWithLifecycle()?.value?.enrollmentPanel()?.submitting == true
    val showingRoster = currentRoute == ROSTER_ROUTE
    val showingEnrollments = currentRoute == MY_ENROLLMENTS_ROUTE
    val enrollmentFactory = createMyEnrollments?.takeIf { profile.canManageOwnEnrollments() }
    val showingManage = currentRoute == MANAGE_ACTIVITIES_ROUTE
    val canManage = profile.canCreateActivity()
    val rosterFactory = createRoster?.takeIf { canManage }
    val openManage: (() -> Unit)? = if (canManage) ({
        if (navController.currentDestination?.route == AstaDestination.Dashboard.route) {
            navController.navigate(managementRoute())
        }
    }) else null
    val editEntry = backStackEntry?.takeIf { it.destination.route == EDIT_ACTIVITY_ROUTE }
    val editBusy = if (editEntry != null && canManage) {
        val model = remember(editEntry) {
            val factory = viewModelFactory { initializer { editActivityForm(editEntry.activityId(), profile) } }
            ViewModelProvider(editEntry, factory)[ActivityEditViewModel::class.java]
        }
        model.state.collectAsStateWithLifecycle().value.busy
    } else false
    val createFactory = remember(profile, createActivityForm) {
        if (canManage) {
            viewModelFactory { initializer { createActivityForm(profile) } }
        } else null
    }
    val createEntry = backStackEntry?.takeIf { it.destination.route == CREATE_ACTIVITY_ROUTE }
    val creationBusy = if (createEntry != null && createFactory != null) {
        val viewModel = remember(createEntry, createFactory) {
            ViewModelProvider(createEntry, createFactory)[ActivityCreateViewModel::class.java]
        }
        viewModel.state.collectAsStateWithLifecycle().value.busy
    } else false
    val openCreate: (() -> Unit)? = if (createFactory == null) null else ({
        if (navController.currentDestination?.route == AstaDestination.Dashboard.route) {
            navController.navigate(CREATE_ACTIVITY_ROUTE)
        }
    })

    val openTab: (AstaDestination) -> Unit = { destination ->
        if (navController.currentDestination?.route != destination.route) {
            navController.navigate(destination.route) {
                popUpTo(AstaDestination.Dashboard.route)
                launchSingleTop = true
            }
        }
    }

    fun forumModel(entry: NavBackStackEntry): ForumViewModel {
        val factory = viewModelFactory { initializer { createForum(profile) } }
        return ViewModelProvider(entry, factory)[ForumViewModel::class.java]
    }

    val canPublishQuestion = profile.role == UserRole.HIGHSCHOOL_STUDENT
    val showingQuestionForm = currentRoute == CREATE_QUESTION_ROUTE
    val questionModel = if (showingQuestionForm && canPublishQuestion) {
        remember(backStackEntry) { forumModel(navController.getBackStackEntry(AstaDestination.Forum.route)) }
    } else null
    val questionBusy = questionModel?.form?.collectAsStateWithLifecycle()?.value?.saving == true
    val threadEntry = backStackEntry?.takeIf { currentRoute == QUESTION_DETAIL_ROUTE }
    fun threadModel(entry: NavBackStackEntry): QuestionDetailViewModel {
        val id = checkNotNull(entry.arguments?.getString(QUESTION_ID_ARGUMENT))
        val factory = viewModelFactory { initializer { createQuestionDetail(id, profile) } }
        return ViewModelProvider(entry, factory)[QuestionDetailViewModel::class.java]
    }
    val thread = if (threadEntry == null) null else remember(threadEntry) { threadModel(threadEntry) }
    val threadBusy = thread?.state?.collectAsStateWithLifecycle()?.value?.saving == true
    fun markActivityListsForRefresh() {
        for ((route, key) in listOf(
            MANAGE_ACTIVITIES_ROUTE to REFRESH_MANAGEMENT,
            AstaDestination.Activities.route to REFRESH_ACTIVITY_FEED
        )) {
            try {
                navController.getBackStackEntry(route).savedStateHandle[key] = true
            } catch (_: IllegalArgumentException) {
                // This list is outside the current back stack.
            }
        }
    }

    AstaAppScaffold(
        title = when {
            threadEntry != null -> stringResource(R.string.question_detail_title)
            showingQuestionForm -> stringResource(R.string.forum_create)
            selectedTab == AstaDestination.Forum -> stringResource(R.string.forum_title)
            showingUsers -> stringResource(R.string.admin_users_title)
            userEntry != null -> stringResource(when {
                userEntry.isNewAdminUser() && userTools?.usesInvitations == true -> R.string.invitation_create
                userEntry.isNewAdminUser() -> R.string.add_user_title
                else -> R.string.admin_users_edit
            })
            showingManage -> stringResource(R.string.activity_manage_title)
            editEntry != null -> stringResource(R.string.activity_detail_edit)
            showingEnrollments -> stringResource(R.string.my_enrollments_title)
            showingRoster -> stringResource(R.string.roster_title)
            activityDetailEntry != null -> stringResource(R.string.activity_detail_title)
            createEntry != null -> stringResource(R.string.activity_create_title)
            else -> selectedTab?.takeUnless { it == AstaDestination.Dashboard }?.let { stringResource(it.label) }
        },
        onNavigateBack = if ((threadEntry != null && !threadBusy) || (showingQuestionForm && !questionBusy) || showingRoster || showingEnrollments || showingUsers || (userEntry != null && !userBusy) || (activityDetailEntry != null && !activityDetailBusy) || showingManage || (createEntry != null && !creationBusy) || (editEntry != null && !editBusy)) {
            { navController.popBackStack() }
        } else null,
        bottomBar = {
            if (selectedTab != null) {
                AstaNavigationBar(selectedTab, openTab)
            }
        }
    ) { modifier ->
        NavHost(
            navController = navController,
            startDestination = AstaDestination.Dashboard.route,
            modifier = modifier.fillMaxSize()
        ) {
            composable(AstaDestination.Dashboard.route) { entry ->
                when (profile.role) {
                    UserRole.ADMIN -> {
                        var catalogOpen by rememberSaveable { mutableStateOf(false) }
                        val catalog = createCatalogArchive?.let { create ->
                            remember(entry) {
                                val factory = viewModelFactory { initializer { create() } }
                                ViewModelProvider(entry, factory)[CatalogArchiveViewModel::class.java]
                            }
                        }
                        AdminDashboardScreen(
                            onCreateActivity = openCreate, onManageActivities = openManage, onManageUsers = openUsers,
                            onArchiveCatalog = catalog?.let {
                                {
                                    it.showSchools()
                                    catalogOpen = true
                                }
                            }
                        )
                        if (catalogOpen && catalog != null) {
                            val state by catalog.state.collectAsStateWithLifecycle()
                            LaunchedEffect(catalog) {
                                if (state.entries.isEmpty() && !state.busy && state.message == null) catalog.refresh()
                            }
                            CatalogArchiveDialog(
                                state, catalog::showSchools, catalog::showPrograms, catalog::refresh,
                                catalog::archive, catalog::edit, catalog::changeEditor, catalog::save,
                                catalog::closeEditor, onClose = { catalogOpen = false }
                            )
                        }
                    }
                    UserRole.PROFESSOR -> ProfessorDashboardScreen(onCreateActivity = openCreate, onManageActivities = openManage)
                    UserRole.STUDENT -> StudentDashboardScreen()
                    UserRole.HIGHSCHOOL_STUDENT -> HighSchoolDashboardScreen()
                }
            }
            composable(AstaDestination.Activities.route) { entry ->
                val viewModel = remember(entry, activityFeedFactory) {
                    ViewModelProvider(entry, activityFeedFactory)[ActivityFeedViewModel::class.java]
                }
                val state by viewModel.state.collectAsStateWithLifecycle()
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME, lifecycleOwner = entry) {
                    if (entry.savedStateHandle.remove<Boolean>(REFRESH_ACTIVITY_FEED) == true) viewModel.refresh()
                }
                ActivitiesScreen(
                    state,
                    onRetry = viewModel::retry,
                    onFiltersChange = viewModel::updateFilters,
                    onLoadMore = viewModel::loadMore,
                    onActivityClick = { id ->
                        if (navController.currentDestination?.route == AstaDestination.Activities.route) {
                            navController.navigate(activityDetailRoute(id))
                        }
                    }
                )
            }
            if (createFactory != null) {
                composable(CREATE_ACTIVITY_ROUTE) { entry ->
                    val viewModel = remember(entry, createFactory) {
                        ViewModelProvider(entry, createFactory)[ActivityCreateViewModel::class.java]
                    }
                    val state by viewModel.state.collectAsStateWithLifecycle()
                    BackHandler(enabled = state.busy) { }
                    LaunchedEffect(state.createdActivityId) {
                        val id = state.createdActivityId ?: return@LaunchedEffect
                        if (navController.currentBackStackEntry == entry) {
                            navController.navigate(activityDetailRoute(id, notice = "created")) {
                                popUpTo(CREATE_ACTIVITY_ROUTE) { inclusive = true }
                            }
                        }
                    }
                    ActivityCreateScreen(
                        state, viewModel::updateForm, viewModel::selectSchool,
                        viewModel::findSchool, viewModel::loadSchools, viewModel::submit
                    )
                }
            }
            if (canManage) {
                composable(MANAGE_ACTIVITIES_ROUTE, arguments = listOf(activityNoticeArgument())) { entry ->
                    val notice = entry.arguments?.getString(ACTIVITY_NOTICE_ARGUMENT)
                    val initialStatus = ActivityStatus.entries.firstOrNull { it.name == notice } ?: ActivityStatus.PUBLISHED
                    val model = remember(entry) {
                        val factory = viewModelFactory { initializer { manageActivities(profile, initialStatus) } }
                        ViewModelProvider(entry, factory)[ActivityManagementViewModel::class.java]
                    }
                    LifecycleEventEffect(Lifecycle.Event.ON_RESUME, lifecycleOwner = entry) {
                        if (entry.savedStateHandle.remove<Boolean>(REFRESH_MANAGEMENT) == true) model.refresh()
                    }
                    val state by model.state.collectAsStateWithLifecycle()
                    ActivityManagementScreen(
                        state, notice = when (initialStatus) {
                            ActivityStatus.CANCELLED -> R.string.activity_cancelled_success
                            ActivityStatus.REMOVED -> R.string.activity_removed_success
                            ActivityStatus.PUBLISHED -> null
                        },
                        onStatus = model::selectStatus, onDate = model::selectDate, onRetry = model::retry,
                        onLoadMore = model::loadMore,
                        onOpen = { id ->
                            if (navController.currentBackStackEntry == entry) {
                                navController.navigate(activityDetailRoute(id))
                            }
                        }
                    )
                }
                composable(EDIT_ACTIVITY_ROUTE, arguments = listOf(activityIdArgument())) { entry ->
                    val id = entry.activityId()
                    val model = remember(entry) {
                        val factory = viewModelFactory { initializer { editActivityForm(id, profile) } }
                        ViewModelProvider(entry, factory)[ActivityEditViewModel::class.java]
                    }
                    val state by model.state.collectAsStateWithLifecycle()
                    BackHandler(enabled = state.busy) { }
                    LaunchedEffect(state.result) {
                        val result = state.result ?: return@LaunchedEffect
                        if (navController.currentBackStackEntry != entry) return@LaunchedEffect
                        when (result) {
                            ActivityEditResult.SAVED -> {
                                markActivityListsForRefresh()
                                navController.navigate(activityDetailRoute(id, notice = "saved")) {
                                    popUpTo(ACTIVITY_DETAIL_ROUTE) { inclusive = true }
                                }
                            }
                            ActivityEditResult.CANCELLED, ActivityEditResult.REMOVED ->
                                navController.navigate(managementRoute(result.name)) {
                                    popUpTo(AstaDestination.Dashboard.route)
                                }
                        }
                    }
                    LaunchedEffect(state.scheduleSaved, state.needsReload) {
                        if (!state.scheduleSaved && !state.needsReload) return@LaunchedEffect
                        navController.previousBackStackEntry
                            ?.takeIf { it.destination.route == ACTIVITY_DETAIL_ROUTE }
                            ?.savedStateHandle?.set(REFRESH_ACTIVITY_DETAIL, true)
                        markActivityListsForRefresh()
                    }
                    ActivityEditScreen(
                        state, model::updateForm, model::reload, model::save, model::cancelActivity, model::removeActivity,
                        model::openTerm, model::changeTerm, model::closeTerm, model::saveTerm, model::removeTerm
                    )
                }
            }
            if (rosterFactory != null) {
                composable(ROSTER_ROUTE, arguments = listOf(activityIdArgument())) { entry ->
                    val model = remember(entry) {
                        val factory = viewModelFactory { initializer { rosterFactory(entry.activityId(), profile) } }
                        ViewModelProvider(entry, factory)[ParticipantManagementViewModel::class.java]
                    }
                    val state by model.state.collectAsStateWithLifecycle()
                    ParticipantManagementScreen(
                        state, model::refresh, model::loadMore, model::changeCode, model::lookup,
                        model::add, model::remove, model::updateCapacity
                    )
                }
            }
            composable(
                ACTIVITY_DETAIL_ROUTE,
                arguments = listOf(activityIdArgument(), activityNoticeArgument())
            ) { entry ->
                val id = entry.activityId()
                val viewModel = remember(entry) { activityDetailModel(entry) }
                val state by viewModel.state.collectAsStateWithLifecycle()
                val invitation by viewModel.invitation.collectAsStateWithLifecycle()
                BackHandler(enabled = state.enrollmentPanel()?.submitting == true) { }
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME, lifecycleOwner = entry) {
                    if (entry.savedStateHandle.remove<Boolean>(REFRESH_ACTIVITY_DETAIL) == true) viewModel.refreshDetails()
                }
                ActivityDetailScreen(
                    state, onRetry = viewModel::retry,
                    invitation = invitation, onGenerateInvitation = viewModel::generateInvitation,
                    onEnroll = {
                        markActivityListsForRefresh()
                        viewModel.enroll()
                    },
                    onCheckEnrollment = viewModel::checkEnrollment,
                    onChangeEnrollment = { action, text ->
                        markActivityListsForRefresh()
                        navController.previousBackStackEntry?.takeIf { it.destination.route == MY_ENROLLMENTS_ROUTE }
                            ?.savedStateHandle?.set(REFRESH_ENROLLMENT_ACTIVITY, id)
                        viewModel.changeEnrollment(action, text)
                    },
                    onEditActivity = if (canManage) ({ activityId ->
                        if (navController.currentBackStackEntry == entry) {
                            navController.navigate("edit-activity/${encodedActivityId(activityId)}")
                        }
                    }) else null,
                    onManageRoster = if (rosterFactory != null) ({ activityId ->
                        if (navController.currentBackStackEntry == entry) {
                            entry.savedStateHandle[REFRESH_ACTIVITY_DETAIL] = true
                            navController.navigate("roster/${encodedActivityId(activityId)}")
                        }
                    }) else null,
                    notice = when (entry.arguments?.getString(ACTIVITY_NOTICE_ARGUMENT)) {
                        "created" -> R.string.activity_create_success
                        "saved" -> R.string.activity_edit_success
                        else -> null
                    }
                )
            }
            if (userTools != null) adminUserScreens(navController, profile.id, userTools)
            composable(AstaDestination.Forum.route) { entry ->
                val model = remember(entry) { forumModel(entry) }
                val onCreate = if (canPublishQuestion) ({
                    if (navController.currentBackStackEntry == entry) {
                        model.beginQuestion()
                        navController.navigate(CREATE_QUESTION_ROUTE)
                    }
                }) else null
                ForumScreen(model, onCreate) { id ->
                    if (navController.currentBackStackEntry == entry) {
                        navController.navigate("question/${Uri.encode(id)}")
                    }
                }
            }
            composable(QUESTION_DETAIL_ROUTE, arguments = listOf(navArgument(QUESTION_ID_ARGUMENT) {
                type = NavType.StringType
            })) { entry ->
                val model = remember(entry) { threadModel(entry) }
                val detail by model.state.collectAsStateWithLifecycle()
                val root = remember(entry) { navController.getBackStackEntry(AstaDestination.Forum.route) }
                BackHandler(enabled = detail.saving) { }
                LaunchedEffect(detail.question) {
                    detail.question?.let { forumModel(root).updateQuestion(it) }
                }
                QuestionDetailScreen(
                    detail, profile.id, profile.displayName, model.eligible, model.writesAvailable,
                    model::retry, model::selectSort, model::loadMore, model::changeDraft, model::submit,
                    model::startEdit, model::cancelEdit, model::remove
                )
            }
            if (canPublishQuestion) {
                composable(CREATE_QUESTION_ROUTE) { entry ->
                    val root = remember(entry) { navController.getBackStackEntry(AstaDestination.Forum.route) }
                    val model = remember(root) { forumModel(root) }
                    val form by model.form.collectAsStateWithLifecycle()
                    val feed by model.state.collectAsStateWithLifecycle()
                    BackHandler(enabled = form.saving) { }
                    LaunchedEffect(form.finished) {
                        if (form.finished && navController.currentBackStackEntry == entry) navController.popBackStack()
                    }
                    CreateQuestionScreen(form, feed, model::editDraft, model::publish, model::loadSchools)
                }
            }
            if (enrollmentFactory != null) {
                composable(MY_ENROLLMENTS_ROUTE) { entry ->
                    val model = remember(entry) {
                        val factory = viewModelFactory { initializer { enrollmentFactory(profile) } }
                        ViewModelProvider(entry, factory)[MyEnrollmentsViewModel::class.java]
                    }
                    val state by model.state.collectAsStateWithLifecycle()
                    LifecycleEventEffect(Lifecycle.Event.ON_RESUME, lifecycleOwner = entry) {
                        entry.savedStateHandle.remove<String>(REFRESH_ENROLLMENT_ACTIVITY)?.let(model::refreshRow)
                    }
                    MyEnrollmentsScreen(state, onRefresh = model::refresh, onMore = model::loadMore, onOpen = { id ->
                        if (navController.currentBackStackEntry == entry) navController.navigate(activityDetailRoute(id))
                    })
                }
            }
            composable(AstaDestination.Profile.route) {
                ProfileScreen(logout, onSignOut, onMyEnrollments = if (enrollmentFactory != null) ({
                    if (navController.currentDestination?.route == AstaDestination.Profile.route) {
                        navController.navigate(MY_ENROLLMENTS_ROUTE)
                    }
                }) else null)
            }
        }
    }
}

private const val ACTIVITY_ID_ARGUMENT = "activityId"
private const val ACTIVITY_NOTICE_ARGUMENT = "notice"
private const val MY_ENROLLMENTS_ROUTE = "my-enrollments"
private const val REFRESH_ENROLLMENT_ACTIVITY = "refreshEnrollmentActivity"
private const val REFRESH_MANAGEMENT = "refreshManagement"
private const val ACTIVITY_DETAIL_ROUTE = "activity/{$ACTIVITY_ID_ARGUMENT}?$ACTIVITY_NOTICE_ARGUMENT={$ACTIVITY_NOTICE_ARGUMENT}"
private const val MANAGE_ACTIVITIES_ROUTE = "manage-activities?$ACTIVITY_NOTICE_ARGUMENT={$ACTIVITY_NOTICE_ARGUMENT}"
private const val EDIT_ACTIVITY_ROUTE = "edit-activity/{$ACTIVITY_ID_ARGUMENT}"
private const val ROSTER_ROUTE = "roster/{$ACTIVITY_ID_ARGUMENT}"
private const val REFRESH_ACTIVITY_FEED = "refreshActivityFeed"
private const val REFRESH_ACTIVITY_DETAIL = "refreshActivityDetail"
private const val QUESTION_ID_ARGUMENT = "questionId"
private const val QUESTION_DETAIL_ROUTE = "question/{$QUESTION_ID_ARGUMENT}"
private const val CREATE_QUESTION_ROUTE = "create-question"
private const val CREATE_ACTIVITY_ROUTE = "create-activity"

private fun activityIdArgument() = navArgument(ACTIVITY_ID_ARGUMENT) { type = NavType.StringType }

private fun activityNoticeArgument() = navArgument(ACTIVITY_NOTICE_ARGUMENT) {
    type = NavType.StringType
    defaultValue = ""
}

private fun NavBackStackEntry.activityId(): String =
    checkNotNull(arguments?.getString(ACTIVITY_ID_ARGUMENT)).removePrefix("id-")

private fun encodedActivityId(id: String): String = "id-${Uri.encode(id)}"

private fun activityDetailRoute(id: String, notice: String = ""): String =
    "activity/${encodedActivityId(id)}" + noticeArgument(notice)

private fun managementRoute(notice: String = ""): String = "manage-activities" + noticeArgument(notice)

private fun noticeArgument(notice: String): String = if (notice.isEmpty()) "" else "?$ACTIVITY_NOTICE_ARGUMENT=$notice"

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
