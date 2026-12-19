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
        // Only for JSyn (the synthesizer the Media3 MIDI module needs) and Tesseract (offline OCR with Hebrew).
        maven("https://jitpack.io") {
            content { includeGroup("com.github.philburk"); includeGroup("cz.adaptech.tesseract4android") }
        }
    }
}

rootProject.name = "AllFiles"
include(":app")
