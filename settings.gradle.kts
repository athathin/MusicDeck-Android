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
        // NewPipe's YouTube extractor (streaming) is published there
        maven("https://jitpack.io")
    }
}

rootProject.name = "MusicDeck"
include(":app")
