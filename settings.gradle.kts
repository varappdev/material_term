pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

// Incubating for years, but what Gradle recommends.
@Suppress("UnstableApiUsage")
dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "material-term"

include(":terminal-core")
include(":terminal-ui")
include(":terminal-pty")
include(":desktop-app")
