import groovy.json.JsonSlurper
import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.google.services)
}

googleServices {
    missingGoogleServicesStrategy = MissingGoogleServicesStrategy.IGNORE
}

android {
    namespace = "rs.astasad.app"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "rs.astasad.app"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("boolean", "FIREBASE_CLOUD", "false")
    }

    buildTypes {
        create("cloudDebug") {
            initWith(getByName("debug"))
            matchingFallbacks += "debug"
            buildConfigField("boolean", "FIREBASE_CLOUD", "true")
        }
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}

abstract class VerifyCloudFirebaseConfig : DefaultTask() {
    @get:InputFiles
    abstract val configFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val message = "Place the verified rs.astasad.app Firebase config for a-sta-sad-dev in app/src/cloudDebug/google-services.json."
        val file = configFile.get().asFile
        check(file.isFile) { message }
        val config = runCatching { JsonSlurper().parse(file) as? Map<*, *> }.getOrNull()
        val project = config?.get("project_info") as? Map<*, *>
        val clients = config?.get("client") as? List<*>
        check(project?.get("project_id") == "a-sta-sad-dev" &&
            project["project_number"] == "1055832708339" &&
            clients.orEmpty().any { entry ->
                val client = entry as? Map<*, *>
                val info = client?.get("client_info") as? Map<*, *>
                val android = info?.get("android_client_info") as? Map<*, *>
                val keys = client?.get("api_key") as? List<*>
                info?.get("mobilesdk_app_id") == "1:1055832708339:android:e80fdf444c7218b8099386" &&
                    android?.get("package_name") == "rs.astasad.app" &&
                    keys.orEmpty().any { ((it as? Map<*, *>)?.get("current_key") as? String)?.isNotBlank() == true }
            }
        ) { message }
    }
}

val verifyCloudFirebaseConfig = tasks.register<VerifyCloudFirebaseConfig>("verifyCloudFirebaseConfig") {
    configFile.set(layout.projectDirectory.file("src/cloudDebug/google-services.json"))
}
tasks.matching { it.name == "processCloudDebugGoogleServices" }.configureEach {
    dependsOn(verifyCloudFirebaseConfig)
}
