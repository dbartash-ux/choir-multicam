plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "org.choirmulticam"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.choirmulticam"
        // 29 = Android 10: MediaStore.Downloads (take.json sidecars) and
        // foregroundServiceType="camera|microphone" both start at API 29.
        minSdk = 29
        targetSdk = 35
        // In CI the run number becomes the version, so every build is a
        // legitimate upgrade of the previous one on the phone.
        val ciRun = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull()
        versionCode = ciRun ?: 1
        versionName = if (ciRun != null) "0.1.$ciRun" else "0.1.0-dev"
    }

    signingConfigs {
        // A fixed, PUBLIC debug key that lives in the repo. CI's default debug
        // keystore is generated fresh on every run, so every build had a
        // different signature and had to be uninstalled before reinstalling.
        // Debug only: a real release key belongs in CI secrets (and its SHA-1
        // in the Google Cloud project, once Drive upload returns).
        // SHA-1: D7:56:58:6E:36:9B:66:4D:7A:01:78:09:66:CF:65:0C:0D:61:9F:E0
        create("fixedDebug") {
            storeFile = rootProject.file("keystore/choir-debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("fixedDebug")
        }
        release {
            // No shrinking in the MVP: keeps builds fast on the Chromebook and
            // the APK is only ever sideloaded during development.
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true   // BuildConfig.VERSION_NAME for manifest.json's appVersion
    }

    testOptions {
        unitTests {
            // SessionLog calls android.util.Log; with default values the stub
            // returns 0 instead of throwing, so the line-format logic is
            // testable on the JVM.
            isReturnDefaultValues = true
            all {
                // Gives JVM unit tests access to protocol/ at the repo root.
                it.systemProperty("repoRoot", rootProject.projectDir.parentFile.absolutePath)
            }
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.video)
    implementation(libs.androidx.camera.view)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)

    debugImplementation(libs.androidx.compose.ui.tooling)

    testImplementation(libs.junit)
    testImplementation(libs.json)
}
