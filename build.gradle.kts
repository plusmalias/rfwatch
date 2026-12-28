// Root build file. Plugin versions are declared here once and applied per-module.
//
// Toolchain (verified Dec 2026):
//   AGP 8.13.2    — last 8.x line; supports compileSdk up to API 36.1, needs Gradle >= 8.13, JDK 17.
//   Kotlin 2.3.21 — KGP tested with AGP 8.2.2–9.0.0 and Gradle 7.6.3–9.3.0 (kotlinlang.org).
//                   AGP 8.13.2 ships R8 8.13.19, the R8 release that added Kotlin 2.3 metadata support.
//   KSP 2.3.16    — KSP is versioned independently of Kotlin since 2.3.0; needs KGP >= 2.2.10,
//                   Gradle >= 8.13, AGP >= 8.12.
// Moving to AGP 9 / compileSdk 37 also means moving to AGP's built-in Kotlin; that is a separate
// migration and is not needed for Play's API 36 target requirement.
plugins {
    id("com.android.application") version "8.13.2" apply false
    id("org.jetbrains.kotlin.android") version "2.3.21" apply false
    id("org.jetbrains.kotlin.jvm") version "2.3.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.3.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.3.21" apply false
    id("com.google.devtools.ksp") version "2.3.16" apply false
}
