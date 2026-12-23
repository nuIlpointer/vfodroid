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

rootProject.name = "VfoDroid"

// Windows 版だけをビルドするときは -PdesktopOnly=true (Android SDK が不要になる)
if (providers.gradleProperty("desktopOnly").orNull != "true") {
    include(":app")
}
include(":desktop")
