// Practice apps for testing the spyware check. A build of its own: nothing here is part of RF Watch. See README.md.
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "rfwatch-practice"
include(":hidden")
include(":accessibility")
include(":notifications")
include(":oldtarget")
include(":address")
include(":copied")
