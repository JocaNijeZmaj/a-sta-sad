package rs.astasad.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import rs.astasad.app.data.repository.firebase.FirebaseActivityRepository
import rs.astasad.app.data.repository.firebase.FirebaseAuthRepository
import rs.astasad.app.data.repository.firebase.FirebaseAccountInvitationRepository
import rs.astasad.app.data.repository.firebase.FirebaseAdminUserRepository
import rs.astasad.app.data.repository.firebase.FirebaseQuestionRepository
import rs.astasad.app.data.repository.firebase.FirebaseAnswerRepository
import rs.astasad.app.data.repository.firebase.FirebaseSchoolRepository
import rs.astasad.app.data.repository.firebase.FirebaseProgramRepository
import rs.astasad.app.data.repository.firebase.FirebaseEnrollmentRepository
import rs.astasad.app.data.repository.firebase.FirestoreSessionProfileRepository
import rs.astasad.app.features.admin.CatalogArchiveViewModel
import rs.astasad.app.features.auth.AuthViewModel
import rs.astasad.app.features.auth.InvitationRegistrationViewModel
import rs.astasad.app.features.auth.ProfileSessionViewModel
import rs.astasad.app.features.activities.ActivityFeedViewModel
import rs.astasad.app.features.activities.ActivityCreateViewModel
import rs.astasad.app.features.activities.ActivityDetailViewModel
import rs.astasad.app.features.activities.MyEnrollmentsViewModel
import rs.astasad.app.features.activities.ParticipantManagementViewModel
import rs.astasad.app.features.activities.ActivityEditViewModel
import rs.astasad.app.features.activities.ActivityManagementViewModel
import rs.astasad.app.features.forum.ForumViewModel
import rs.astasad.app.features.forum.QuestionDetailViewModel
import rs.astasad.app.navigation.AstaNavHost
import rs.astasad.app.navigation.AdminUserTools
import rs.astasad.app.ui.theme.AstaTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val lightSystemBar = SystemBarStyle.auto(
            lightScrim = Color.TRANSPARENT,
            darkScrim = Color.BLACK,
            detectDarkMode = { false }
        )
        enableEdgeToEdge(statusBarStyle = lightSystemBar, navigationBarStyle = lightSystemBar)
        val factory = viewModelFactory {
            initializer { AuthViewModel(FirebaseAuthRepository(applicationContext)) }
        }
        val authViewModel = ViewModelProvider(this, factory)[AuthViewModel::class.java]
        val profileFactory = viewModelFactory {
            initializer {
                ProfileSessionViewModel(
                    authViewModel.session,
                    FirestoreSessionProfileRepository(applicationContext)
                )
            }
        }
        val profileViewModel = ViewModelProvider(this, profileFactory)[ProfileSessionViewModel::class.java]
        val activities = FirebaseActivityRepository(applicationContext)
        val schools = FirebaseSchoolRepository(applicationContext)
        val programs = FirebaseProgramRepository(applicationContext)
        val adminUsers = AdminUserTools(FirebaseAdminUserRepository(applicationContext), schools)
        val invitationFactory = viewModelFactory {
            initializer { InvitationRegistrationViewModel(FirebaseAccountInvitationRepository(applicationContext)) }
        }
        val invitationRegistration = ViewModelProvider(this, invitationFactory)[InvitationRegistrationViewModel::class.java]
        val activityFeedFactory = viewModelFactory {
            initializer {
                ActivityFeedViewModel(activities, schools)
            }
        }
        setContent {
            AstaTheme {
                AstaNavHost(
                    authViewModel, profileViewModel, activityFeedFactory,
                    createActivityDetail = { id, profile ->
                        ActivityDetailViewModel(
                            id, profile, activities, schools, FirebaseEnrollmentRepository(applicationContext, profile.id)
                        )
                    },
                    createActivityForm = { profile -> ActivityCreateViewModel(profile, activities, schools) },
                    editActivityForm = { id, profile -> ActivityEditViewModel(id, profile, activities, schools) },
                    manageActivities = { profile, status -> ActivityManagementViewModel(profile, status, activities, schools) },
                    createForum = { profile ->
                        ForumViewModel(profile, FirebaseQuestionRepository(applicationContext, profile.id), schools)
                    },
                    createQuestionDetail = { id, profile ->
                        QuestionDetailViewModel(
                            id, profile, FirebaseQuestionRepository(applicationContext, profile.id),
                            FirebaseAnswerRepository(applicationContext, profile.id), schools
                        )
                    },
                    adminUsers = adminUsers,
                    invitationRegistration = invitationRegistration,
                    createCatalogArchive = { CatalogArchiveViewModel(schools, programs) },
                    createRoster = { id, profile ->
                        ParticipantManagementViewModel(id, profile, activities, FirebaseEnrollmentRepository(applicationContext, profile.id))
                    },
                    createMyEnrollments = { profile ->
                        MyEnrollmentsViewModel(
                            profile, FirebaseEnrollmentRepository(applicationContext, profile.id), activities, schools
                        )
                    }
                )
            }
        }
    }
}
