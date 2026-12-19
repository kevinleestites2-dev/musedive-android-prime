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
        // Kadb's spake2-java transitive is published only on JitPack.
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "MuseDive-Android"

include(":core")
include(":app")
include(":avatar")
