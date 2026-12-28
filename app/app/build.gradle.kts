plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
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
            isMinifyEnabled = true         // R8 leaves out code nothing uses (rules: proguard-rules.pro)
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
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
    testImplementation(libs.junit)
    testImplementation(libs.json)   // Android's org.json is only a stub in unit tests
    // Draws the real screens on the build machine (ScreensTest), so a change to the design can be looked at
    testImplementation(libs.robolectric)
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    // On-device Gemini Nano (offline mode)
    implementation(libs.mlkit.genai.prompt)
    // Talk to the Kotoba Lens watch app (Galaxy Watch)
    implementation(libs.play.services.wearable)
    // Blur faces on the phone before photos are sent (Settings > Privacy)
    implementation(libs.mlkit.face.detection)
    // Add cards straight into AnkiDroid
    implementation(libs.ankidroid.api)
}

// A release APK must never be produced unsigned or with a made-up key: stop with a message naming what's missing.
tasks.matching { it.name == "packageRelease" }.configureEach {
    doFirst { ReleaseSigning.requireConfigured() }
}
