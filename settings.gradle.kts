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
        // Only for JSyn, the synthesizer the Media3 MIDI module needs.
        maven("https://jitpack.io") {
            content { includeGroup("com.github.philburk") }
        }
    }
}

rootProject.name = "AllFiles"
include(":app")
