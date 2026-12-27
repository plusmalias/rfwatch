import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    kotlin("plugin.serialization") version "1.9.24"
    id("com.google.devtools.ksp") version "1.9.24-1.0.20"
}

// Release signing (optional). Values come from an untracked keystore.properties in the repo root, or
// from the environment variables named here; the file wins. With none set, release builds are unsigned.
val signingValues: Map<String, String> = run {
    val file = rootProject.file("keystore.properties")
    val props = Properties().apply { if (file.isFile) file.inputStream().use { load(it) } }
    mapOf(
        "storeFile" to "RFWATCH_KEYSTORE_FILE",
        "storePassword" to "RFWATCH_KEYSTORE_PASSWORD",
        "keyAlias" to "RFWATCH_KEY_ALIAS",
        "keyPassword" to "RFWATCH_KEY_PASSWORD",
    ).mapNotNull { (key, env) ->
        (props.getProperty(key) ?: providers.environmentVariable(env).orNull)
            ?.takeIf { it.isNotBlank() }?.let { key to it }
    }.toMap()
}
val missingSigning = listOf("storeFile", "storePassword", "keyAlias", "keyPassword") - signingValues.keys
if (signingValues.isNotEmpty() && missingSigning.isNotEmpty()) {
    throw GradleException("Release signing is only partly configured; missing: ${missingSigning.joinToString()}")
}

android {
    namespace = "com.rfwatch.app"
    val playTargetSdk = (findProperty("playTargetSdk") as String?)?.toIntOrNull() ?: 34
    compileSdk = maxOf(34, playTargetSdk)

    defaultConfig {
        applicationId = "com.rfwatch.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "0.4.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        vectorDrawables { useSupportLibrary = true }
        buildConfigField("boolean", "IS_PLAY_BUILD", "false")
        buildConfigField("boolean", "ALLOW_STALKERWARE_SCAN", "true")
        buildConfigField("boolean", "ALLOW_DISGUISED_ICON", "true")
    }

    // Flavors:
    // - offline (default): no INTERNET permission; full local feature set.
    // - mapsOnline: adds INTERNET purely for OSM map tiles; full local feature set.
    // - play: offline-first Google Play variant (strips INTERNET, QUERY_ALL_PACKAGES,
    //   ACCESS_BACKGROUND_LOCATION, and LauncherCalculator alias). Pass -PplayTargetSdk=36
    //   for Play uploads (needs the android-36 platform).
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
        create("play") {
            dimension = "net"
            targetSdk = playTargetSdk
            versionNameSuffix = "-play"
            buildConfigField("boolean", "IS_PLAY_BUILD", "true")
            buildConfigField("boolean", "ALLOW_STALKERWARE_SCAN", "false")
            buildConfigField("boolean", "ALLOW_DISGUISED_ICON", "false")
        }
    }

    signingConfigs {
        if (signingValues.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(signingValues.getValue("storeFile"))
                storePassword = signingValues.getValue("storePassword")
                keyAlias = signingValues.getValue("keyAlias")
                keyPassword = signingValues.getValue("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
        buildConfig = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

// Room writes each schema version here; commit it, MigrationsTest checks upgrades against it.
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(project(":core"))

    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-service:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.navigation:navigation-compose:2.8.0")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Room with KSP; encrypted at runtime via SQLCipher SupportFactory.
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // SQLCipher — database encryption (16 KB page-size compatible). Key is wrapped by Android Keystore.
    implementation("net.zetetic:sqlcipher-android:4.12.0")
    implementation("androidx.sqlite:sqlite-ktx:2.4.0")

    // Preferences.
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Biometric app lock.
    implementation("androidx.biometric:biometric:1.1.0")

    // Offline-first maps via osmdroid (offline flavor strips INTERNET and stays strictly offline).
    implementation("org.osmdroid:osmdroid-android:6.1.18")
    implementation("androidx.annotation:annotation:1.8.2")
    implementation("androidx.fragment:fragment:1.8.2")
    implementation("com.squareup.okio:okio:3.6.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test:1.9.24")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    testImplementation("androidx.room:room-testing:2.6.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
    testImplementation("org.xerial:sqlite-jdbc:3.41.2.2")

    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}
