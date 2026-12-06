plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.google.services) apply false
}

// Windows workaround: on some PCs folders get the "read-only" attribute, and JDK 25 (the JDK bundled with
// current Android Studio) refuses to delete read-only folders, which makes rebuilds fail with
// AccessDeniedException. Clearing the attribute on the build folders before building avoids that.
if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true)) {
    listOf(file("build"), file("app/build")).filter { it.isDirectory }.forEach { root ->
        root.walkTopDown().filter { it.isDirectory }.forEach {
            runCatching { java.nio.file.Files.setAttribute(it.toPath(), "dos:readonly", false) }
        }
    }
}
