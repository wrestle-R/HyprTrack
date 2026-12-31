plugins {
    id("com.android.application") version "8.12.1"
}

// No dependency on the target app, Kotlin or AndroidX. This APK only drives
// the optimized copy signed with the throwaway runner's debug certificate.
android {
    namespace = "app.hyprtrack.upgrade"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.hyprtrack.upgrade"
        minSdk = 29
        targetSdk = 36
    }
}
