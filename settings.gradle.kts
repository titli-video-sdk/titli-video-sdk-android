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
        maven("https://jitpack.io") // LiveKit's transitive audioswitch dependency
    }
}
rootProject.name = "titli-video-sdk-android"
include(":titli-video-sdk", ":sample")
