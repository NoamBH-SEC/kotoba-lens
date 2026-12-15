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

    signingConfigs {
        create("release") {
            // Uses your own key from GitHub secrets if you add one, otherwise the key in this folder.
            storeFile = file(System.getenv("KEYSTORE_FILE") ?: "kotobalens.keystore")
            storePassword = System.getenv("KEYSTORE_PASSWORD") ?: "kotobalens"
            keyAlias = System.getenv("KEY_ALIAS") ?: "kotobalens"
            keyPassword = System.getenv("KEY_PASSWORD") ?: "kotobalens"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("release")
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
    testOptions { unitTests.isReturnDefaultValues = true }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")   // Android's org.json is only a stub in unit tests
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
