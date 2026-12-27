plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.filex"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.filex"
        minSdk = 33
        targetSdk = 36
        // GitHub's run number, so every build installs over the previous one.
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.6.$versionCode"
        // Every phone with Android 13 or later has one of these. Tor is big, so leave out the rest.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    signingConfigs {
        // The key comes from GitHub secrets and never lives in the repo. Without it, builds are
        // signed with a throwaway key: they install, but not over a build with a different key.
        System.getenv("FILEX_KEYSTORE")?.takeIf { it.isNotBlank() }?.let { path ->
            create("release") {
                storeFile = file(path)
                storePassword = System.getenv("FILEX_KEYSTORE_PASSWORD")
                keyAlias = "filex"
                keyPassword = System.getenv("FILEX_KEYSTORE_PASSWORD")
            }
        }
    }

    // For running on an Android emulator, see RealTorTest.
    defaultConfig { testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner" }
    sourceSets.getByName("test").kotlin.srcDirs("src/sharedTest/java")
    sourceSets.getByName("androidTest").kotlin.srcDirs("src/sharedTest/java")

    buildTypes {
        debug { ndk { abiFilters += "x86_64" } }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true }
    packaging { jniLibs.useLegacyPackaging = true }
    // The parts that the Windows app is built from as well.
    sourceSets.getByName("main").kotlin.srcDirs("../shared/core", "../shared/ui", "../shared/far")
    sourceSets.getByName("main").assets.srcDirs("../shared/news")
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all { it.testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    // Reaches phones that are far away, without a server. Only runs while someone is switched on.
    implementation("info.guardianproject:tor-android:0.4.9.18.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation(platform("androidx.compose:compose-bom:2025.10.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:rules:1.7.0")
}

extra["shipped"] = "releaseRuntimeClasspath"
apply(from = rootProject.file("gradle/privacy.gradle.kts"))
tasks.named("preBuild") { dependsOn("checkPrivacy") }

// The tests hold whole films in memory, on both phones.
tasks.withType<Test> { maxHeapSize = "1g" }
