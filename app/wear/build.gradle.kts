// The watch app (Galaxy Watch / Wear OS). It shows what the phone app is saying and has buttons for it.
// It must have the same application id and signing key as the phone app, so the two can talk.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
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
    lint { checkReleaseBuilds = false; abortOnError = false }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation(platform("androidx.compose:compose-bom:2025.05.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.wear.compose:compose-material:1.4.1")
    implementation("androidx.wear.compose:compose-foundation:1.4.1")
    implementation("com.google.android.gms:play-services-wearable:19.0.0")
}

tasks.matching { it.name == "packageRelease" }.configureEach {
    doFirst { ReleaseSigning.requireConfigured() }
}
