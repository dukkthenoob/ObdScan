plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.example.obdscan"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.example.obdscan"
        minSdk = 33   // personal app for a current phone: lets us use the modern BLE API only
        targetSdk = 35
        versionCode = 34
        versionName = "0.1.33"
    }
    // Lets code read BuildConfig.VERSION_NAME, used by the update checker to compare
    // against the latest GitHub release.
    buildFeatures { buildConfig = true }
    // A fixed debug key, checked into the repo, so every build - whether made by GitHub Actions
    // or a local Android Studio - signs with the SAME certificate. Without this, each machine (and
    // each CI run) generates its own random debug key, and Android refuses to install a new build
    // as an "update" over an old one signed differently - it has to be uninstalled first every time.
    // This is a non-secret debug-only key (Android's own default "androiddebugkey" convention); it's
    // never used for a Play Store release, only for installing your own builds on your own phone.
    signingConfigs {
        getByName("debug") {
            storeFile = rootProject.file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }
    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.13.1") // FileProvider, for sharing large text as a file
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
}
