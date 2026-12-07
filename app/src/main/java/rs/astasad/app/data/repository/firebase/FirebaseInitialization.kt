package rs.astasad.app.data.repository.firebase

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import rs.astasad.app.BuildConfig

@Synchronized
internal fun configuredFirebaseApp(context: Context): FirebaseApp? {
    // This regression baseline runs only against the debug emulators.
    if (!BuildConfig.DEBUG) return null
    val applicationContext = context.applicationContext
    val options = FirebaseOptions.fromResource(applicationContext) ?: return null
    if (options.projectId != "a-sta-sad-dev") return null

    val existing = FirebaseApp.getApps(applicationContext).firstOrNull { it.name == FirebaseApp.DEFAULT_APP_NAME }
    return if (existing == null) FirebaseApp.initializeApp(applicationContext, options)
    else existing.takeIf { it.options == options }
}
