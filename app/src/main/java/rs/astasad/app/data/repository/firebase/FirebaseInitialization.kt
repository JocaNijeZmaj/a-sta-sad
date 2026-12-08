package rs.astasad.app.data.repository.firebase

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import rs.astasad.app.BuildConfig

@Synchronized
internal fun configuredFirebaseApp(context: Context): FirebaseApp? {
    if (!BuildConfig.DEBUG && !BuildConfig.FIREBASE_CLOUD) return null
    val applicationContext = context.applicationContext
    val options = FirebaseOptions.fromResource(applicationContext) ?: return null
    if (options.projectId != "a-sta-sad-dev") return null

    if (BuildConfig.FIREBASE_CLOUD &&
        (options.applicationId != "1:1055832708339:android:e80fdf444c7218b8099386" ||
            applicationContext.packageName != "rs.astasad.app" || options.apiKey.isNullOrBlank())
    ) return null

    // Named cloud app separates persisted Firebase sessions from the emulator variant.
    val name = if (BuildConfig.FIREBASE_CLOUD) "asta-cloud" else FirebaseApp.DEFAULT_APP_NAME
    val existing = FirebaseApp.getApps(applicationContext).firstOrNull { it.name == name }
    return if (existing == null) FirebaseApp.initializeApp(applicationContext, options, name)
    else existing.takeIf { it.options == options }
}
