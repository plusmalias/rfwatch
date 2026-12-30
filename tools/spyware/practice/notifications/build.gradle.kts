plugins {
    id("com.android.application")
}

android {
    namespace = "com.rfwatch.practice.notifications"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.rfwatch.practice.notifications"
        minSdk = 21
        targetSdk = 34
        versionCode = 1
        versionName = "1"
    }
    // An old target is the point of one of these.
    lint { disable += "ExpiredTargetSdkVersion" }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
