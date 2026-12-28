import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    // Kotlin 2.x ships the Compose compiler as a Kotlin plugin (replaces composeOptions).
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

// ---- Release signing --------------------------------------------------------------------
// Secrets are never committed. They are read, in order of precedence, from:
//   1. environment variables RFW_KEYSTORE_PATH, RFW_KEYSTORE_PASSWORD, RFW_KEY_ALIAS,
//      RFW_KEY_PASSWORD (CI: .github/workflows/release.yml), or
//   2. a gitignored keystore.properties in the repository root with keys
//      storeFile, storePassword, keyAlias, keyPassword.
// When neither provides a complete set, release builds are produced UNSIGNED (still
// buildable and inspectable; sign them before upload). The key used here is the Play
// *upload* key; Play App Signing holds the app signing key.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.isFile) f.inputStream().use { load(it) }
}

fun signingValue(env: String, prop: String): String? =
    System.getenv(env)?.takeIf { it.isNotBlank() }
        ?: keystoreProps.getProperty(prop)?.takeIf { it.isNotBlank() }

val releaseStoreFile = signingValue("RFW_KEYSTORE_PATH", "storeFile")
val releaseStorePassword = signingValue("RFW_KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias = signingValue("RFW_KEY_ALIAS", "keyAlias")
val releaseKeyPassword = signingValue("RFW_KEY_PASSWORD", "keyPassword")
val hasReleaseSigning = listOf(releaseStoreFile, releaseStorePassword, releaseKeyAlias, releaseKeyPassword)
    .all { it != null } && rootProject.file(releaseStoreFile!!).isFile

if (!hasReleaseSigning) {
    logger.info("RFWatch: no complete release signing config found; release outputs will be unsigned.")
}

android {
    namespace = "com.rfwatch.app"
    // Google Play: new apps and updates must target Android 16 (API 36) from 31 Aug 2026.
    compileSdk = 36

    defaultConfig {
        applicationId = "com.rfwatch.app"
        minSdk = 26
        targetSdk = 36
        versionCode = 4
        versionName = "0.4.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                // rootProject.file() resolves relative paths against the repo root and keeps
                // absolute paths (CI passes an absolute $RUNNER_TEMP path) unchanged.
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
                enableV1Signing = false // minSdk 26 > 24: v2+ only.
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    // GOOGLE PLAY BUILD = the "offline" flavor (`./gradlew :app:bundleOfflineRelease`).
    // It ships with NO INTERNET permission. The mapsOnline flavor adds INTERNET purely for
    // OSM tile fetching and is distributed outside Play only; it is never the default build.
    flavorDimensions += "net"
    productFlavors {
        create("offline") {
            dimension = "net"
            isDefault = true
        }
        create("mapsOnline") {
            dimension = "net"
            versionNameSuffix = "-online"
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasReleaseSigning) signingConfigs.getByName("release") else null
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            // Store native libs (SQLCipher) uncompressed and page-aligned in the APK/AAB so
            // they load straight from the APK on 16 KB page-size devices (Play requirement).
            useLegacyPackaging = false
        }
    }
    dependenciesInfo {
        // Dependency metadata is encrypted with a Google key and only readable by Play;
        // keep it in the AAB (Play SDK Index checks) but out of sideloaded APKs.
        includeInApk = false
        includeInBundle = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(project(":core"))

    // Compose BOM 2025.12.01 (Compose 1.10, Material3 1.4) — last BOM line built against
    // compileSdk 36; 2026 BOMs move Compose to compileSdk 37, which needs AGP 9.2+.
    val composeBom = platform("androidx.compose:compose-bom:2025.12.01")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.12.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-service:2.10.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    // Icons are frozen at 1.7.8 (final release); pinned explicitly so they never depend on
    // whether a given BOM still lists them.
    implementation("androidx.compose.material:material-icons-extended:1.7.8")

    // Room with KSP; encrypted at runtime via SQLCipher's SupportOpenHelperFactory.
    implementation("androidx.room:room-runtime:2.8.4")
    implementation("androidx.room:room-ktx:2.8.4")
    ksp("androidx.room:room-compiler:2.8.4")

    // SQLCipher — database encryption; key is wrapped by Android Keystore.
    // net.zetetic:sqlcipher-android replaces the deprecated android-database-sqlcipher; its
    // native libs are 16 KB page aligned (PT_LOAD align 0x4000 on all four ABIs, checked).
    // `@aar` (as in SQLCipher's own setup docs) takes the artifact without its transitive
    // deps, so androidx.sqlite stays on the version Room 2.8.4 is built against (2.6.2)
    // instead of 4.22.0's runtime pull of androidx.sqlite 2.7.0 (a mid-2026 release).
    implementation("net.zetetic:sqlcipher-android:4.22.0@aar")
    implementation("androidx.sqlite:sqlite:2.6.2")

    // Device-credential / biometric app lock (BiometricPrompt needs FragmentActivity).
    implementation("androidx.biometric:biometric:1.1.0")
    implementation("androidx.fragment:fragment:1.8.9")
    implementation("androidx.annotation:annotation:1.9.1")

    // Offline-first maps via osmdroid (pure Java, no native code). The offline flavor has no
    // INTERNET permission, so it only renders cached/offline tiles.
    implementation("org.osmdroid:osmdroid-android:6.1.20")

    testImplementation("junit:junit:4.13.2")
}
