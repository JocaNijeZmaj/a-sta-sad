package rs.astasad.app

import android.app.Application
import rs.astasad.app.data.repository.firebase.configuredFirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore

class FirebaseDevApplication : Application() {
    override fun onCreate() {
        super.onCreate()

        val firebaseApp = configuredFirebaseApp(this) ?: return

        FirebaseAuth.getInstance(firebaseApp).useEmulator(EMULATOR_HOST, 9099)
        FirebaseFirestore.getInstance(firebaseApp).useEmulator(EMULATOR_HOST, 8080)
    }

    private companion object {
        const val EMULATOR_HOST = "10.0.2.2"
    }
}
