import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.kotlin.serialization)
}

// Firebase is configured by app/google-services.json (downloaded from the Firebase console, never committed).
// Without it the app still builds and runs; sign-in, AI and announcements are then turned off.
if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
}

// Release signing. Locally: keystore.properties in the project root (never committed, see RELEASING.md).
// On GitHub Actions: the ALLFILES_KEYSTORE_* environment variables, filled from repository secrets.
val keystoreProps = Properties()
val keystorePropsFile: File = rootProject.file("keystore.properties")
if (keystorePropsFile.exists()) {
    val stream = FileInputStream(keystorePropsFile)
    try { keystoreProps.load(stream) } finally { stream.close() }
}
fun signingValue(prop: String, env: String): String? =
    (keystoreProps.getProperty(prop) ?: System.getenv(env))?.takeIf { it.isNotBlank() }
val releaseStoreFile = signingValue("storeFile", "ALLFILES_KEYSTORE_FILE")
val hasReleaseKey = releaseStoreFile != null && rootProject.file(releaseStoreFile).exists()

android {
    namespace = "com.allfiles.app"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "com.allfiles.app"
        minSdk = 28
        targetSdk = 37
        // Bump both in gradle.properties for every release (see RELEASING.md).
        versionCode = (findProperty("allfiles.versionCode") as String?)?.toInt() ?: 1
        versionName = (findProperty("allfiles.versionName") as String?) ?: "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Public addresses (not secrets), set in gradle.properties:
        //  allfiles.aiServerUrl  = your Cloudflare Worker URL, e.g. https://allfiles-ai.<you>.workers.dev
        //  allfiles.updateRepo   = your GitHub "owner/repo" whose releases hold version.json and the APK
        val aiServerUrl = (findProperty("allfiles.aiServerUrl") as String?)?.trim()?.trimEnd('/') ?: ""
        val updateRepo = (findProperty("allfiles.updateRepo") as String?)?.trim() ?: ""
        buildConfigField("String", "AI_SERVER_URL", "\"$aiServerUrl\"")
        buildConfigField("String", "UPDATE_REPO", "\"$updateRepo\"")
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile!!)
                storePassword = signingValue("storePassword", "ALLFILES_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "ALLFILES_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "ALLFILES_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // Phones are ARM. Leaving out the x86 libraries (emulators) saves about 26 MB. To try the release build on
            // an emulator: gradlew assembleRelease -Pallfiles.emulator=true
            if (findProperty("allfiles.emulator") != "true") ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Without a release key (e.g. a fresh clone) the release build is signed with the debug key, so it
            // still installs for testing. Such a build can't update, or be updated by, a properly signed one.
            signingConfig = if (hasReleaseKey) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    androidResources {
        // Builds locales_config.xml from the values-* folders (en + iw) for per-app language.
        generateLocaleConfig = true
    }

    packaging {
        resources {
            excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.biometric)
    implementation(libs.zip4j)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.print)
    implementation(libs.androidx.documentfile)
    implementation(libs.material)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.coil.compose)
    implementation(libs.commonmark)
    implementation(libs.commonmark.gfm.tables)

    // Documents (Phase 2)
    implementation(libs.androidx.pdf.viewer.fragment)
    implementation(libs.androidx.pdf.ink)
    // Page editing, text and pictures on PDFs (Apache 2.0)
    implementation(libs.pdfbox.android)
    implementation(libs.androidx.fragment.compose)
    // Apache POI 6, shaded for Android by poi-on-android (see tools/build-poi.ps1)
    implementation(files("libs/poi-android-6.0.0.jar"))
    implementation(libs.commons.codec)
    implementation(libs.curvesapi)
    implementation(libs.commons.lang3)

    // Media and other types (Phase 3)
    implementation(libs.androidx.exifinterface)
    implementation(libs.coil.gif)
    implementation(libs.coil.svg)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.midi)
    implementation(libs.media3.ui)
    implementation(libs.media3.session)
    implementation(libs.media3.transformer)
    implementation(libs.libarchive)
    implementation(libs.jackcess)
    implementation(libs.commons.logging)

    // Accounts, notifications, AI, updates (Phases 4-6)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.messaging)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play)
    implementation(libs.googleid)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)

    // Scanning and text recognition. Everything runs on the phone. ML Kit's text recognition has no Hebrew, so
    // Tesseract (language files in assets/tessdata) does the OCR; ML Kit only speeds up live English.
    implementation(libs.mlkit.document.scanner)
    implementation(libs.mlkit.text.latin)
    implementation(libs.tesseract)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    testImplementation(libs.junit)
}

// PdfBox-Android reads its fonts from Android assets; unit tests run without Android and need them on the classpath.
val pdfTestAssets: Configuration by configurations.creating { isTransitive = false }
val unpackPdfTestAssets = tasks.register<Sync>("unpackPdfTestAssets") {
    from({ pdfTestAssets.map { zipTree(it) } }) {
        include("assets/**")
        eachFile { path = path.removePrefix("assets/") }
        includeEmptyDirs = false
    }
    into(layout.buildDirectory.dir("pdfTestAssets"))
}
dependencies {
    pdfTestAssets(variantOf(libs.pdfbox.android) { artifactType("aar") })
}
afterEvaluate {
    tasks.withType<Test>().configureEach { classpath += files(unpackPdfTestAssets) }
}
