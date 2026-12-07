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

rootProject.name = "Relay"

// Modules by responsibility (D10, development/docs/08-android.md). Features never depend on each other.
include(":app")
include(":core:strings", ":core:designsystem", ":core:model", ":core:native", ":core:data", ":core:link", ":core:listener")
include(":feature:devices", ":feature:pairing", ":feature:onboarding", ":feature:settings", ":feature:battery", ":feature:calls", ":feature:notifications", ":feature:media", ":feature:photos", ":feature:clipboard", ":feature:share", ":feature:remote", ":feature:apps", ":feature:screen")
