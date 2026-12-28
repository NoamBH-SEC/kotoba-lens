// The watch app (Galaxy Watch / Wear OS). It shows what the phone app is saying and has buttons for it.
// It must have the same application id and signing key as the phone app, so the two can talk.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val buildNumber = (System.getenv("BUILD_NUMBER") ?: "1").toInt()

android {
    namespace = "com.kotobalens.wear"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.kotobalens"
        minSdk = 30
        targetSdk = 35
        versionCode = buildNumber
        versionName = "2.0.$buildNumber"
    }

    // Same key as the phone app (the two must match to talk), from the same protected environment variables.
    // Debug builds use Android's standard debug key.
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
    lint { checkReleaseBuilds = false; abortOnError = true; textReport = true }       // run by CI (lintRelease): errors stop the release
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.wear.compose.material)
    implementation(libs.wear.compose.foundation)
    implementation(libs.play.services.wearable)
}

tasks.matching { it.name == "packageRelease" }.configureEach {
    doFirst { ReleaseSigning.requireConfigured() }
}
