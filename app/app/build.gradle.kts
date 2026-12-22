plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val buildNumber = (System.getenv("BUILD_NUMBER") ?: "1").toInt()

android {
    namespace = "com.kotobalens"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.kotobalens"
        minSdk = 26
        targetSdk = 35
        versionCode = buildNumber
        versionName = "2.0.$buildNumber"
        // Frame generation is built for 64-bit ARM phones (all recent phones, including the Galaxy S25)
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    // AI frame generation (RIFE on ncnn), built when the GitHub build has downloaded ncnn into src/main/cpp/ncnn.
    // Without it the app still builds; the Video screen then offers no smoothing.
    if (file("src/main/cpp/ncnn").exists()) {
        externalNativeBuild { cmake { path = file("src/main/cpp/CMakeLists.txt") } }
        // Use the NDK already on the build machine (its version comes from its source.properties)
        (System.getenv("ANDROID_NDK_LATEST_HOME") ?: System.getenv("ANDROID_NDK_HOME"))?.let { dir ->
            file("$dir/source.properties").takeIf { it.exists() }?.readLines()
                ?.firstOrNull { it.startsWith("Pkg.Revision") }?.substringAfter('=')?.trim()
                ?.let { ndkVersion = it; ndkPath = dir }
        }
        defaultConfig { externalNativeBuild { cmake { arguments += listOf("-DANDROID_STL=c++_static") } } }
    }
    // The model files are read as they are; compressing them in the APK gains nothing
    androidResources { noCompress += listOf("bin", "param") }

    // Release signing comes only from protected environment variables (GitHub Actions secrets in CI); no key or
    // password is kept in the repository. Without them a release build stops with a clear message (see the end
    // of this file). Debug builds use Android's standard debug key, so they build anywhere without secrets.
    val releaseSigning = ReleaseSigning.fromEnv()
    signingConfigs {
        if (releaseSigning != null) create("release") {
            storeFile = file(releaseSigning.storeFile)
            storePassword = releaseSigning.storePassword
            keyAlias = releaseSigning.keyAlias
            keyPassword = releaseSigning.keyPassword
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    lint {
        // Run by CI before a release (gradle lintRelease): errors stop the release. The AnkiDroid library adds
        // rules meant for AnkiDroid's own code, so only Android's own checks count here.
        checkReleaseBuilds = false
        abortOnError = true
        checkDependencies = false
        // AnkiDroid's rules (its code must use its collection's clock); not meant for apps using its API
        disable += setOf("DirectSystemCurrentTimeMillisUsage", "DirectDateInstantiation")
        xmlReport = false
        textReport = true
        textOutput = File("stdout")   // printed in the build log
    }
    testOptions { unitTests.isReturnDefaultValues = true; unitTests.isIncludeAndroidResources = true
        unitTests.all { it.testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL } } }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // Android's org.json is only a stub in unit tests
    // Draws the real screens on the build machine (ScreensTest), so a change to the design can be looked at
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation(platform("androidx.compose:compose-bom:2025.05.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.0")
    implementation("androidx.lifecycle:lifecycle-process:2.9.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    // On-device Gemini Nano (offline mode)
    implementation("com.google.mlkit:genai-prompt:1.0.0")
    // Talk to the Kotoba Lens watch app (Galaxy Watch)
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
    // Blur faces on the phone before photos are sent (Settings > Privacy)
    implementation("com.google.mlkit:face-detection:16.1.7")
    // Add cards straight into AnkiDroid
    implementation("com.github.ankidroid:Anki-Android:api-v1.1.0")
}

// A release APK must never be produced unsigned or with a made-up key: stop with a message naming what's missing.
tasks.matching { it.name == "packageRelease" }.configureEach {
    doFirst { ReleaseSigning.requireConfigured() }
}
