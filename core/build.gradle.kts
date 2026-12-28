// Pure-Kotlin/JVM module: all RF math, estimators, parsers, scoring and rule-pack
// models live here with NO Android dependency, so this module's unit tests run on a
// bare JDK + Gradle (no Android SDK, no device). The :app module wraps these with
// Android sensor/scan plumbing.
plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")
    testImplementation("junit:junit:4.13.2")
    // Version comes from the Kotlin Gradle plugin, so it always matches the compiler.
    testImplementation("org.jetbrains.kotlin:kotlin-test")
}

tasks.test {
    useJUnit()
    testLogging {
        events("passed", "skipped", "failed")
    }
}
