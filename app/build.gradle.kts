plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "app.filex"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.filex"
        minSdk = 33
        targetSdk = 36
        // GitHub's run number, so every build installs over the previous one.
        versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()
        versionName = "0.1.$versionCode"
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

    buildTypes {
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
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation(platform("androidx.compose:compose-bom:2025.10.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
    testImplementation("org.robolectric:robolectric:4.16")
    testImplementation("androidx.test.ext:junit:1.3.0")
    testImplementation(platform("androidx.compose:compose-bom:2025.10.00"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

/**
 * Filex must never report to anyone. This stops the build if any library appears that isn't part of
 * Android's or Kotlin's own open-source toolkits, which is how trackers usually get into an app.
 */
val checkPrivacy by tasks.registering {
    val libraries = configurations.named("releaseRuntimeClasspath").flatMap { it.incoming.artifacts.resolvedArtifacts }
        .map { all -> all.map { it.id.componentIdentifier.displayName }.toSortedSet().toList() }
    inputs.property("libraries", libraries)
    doLast {
        val allowed = listOf("androidx.", "org.jetbrains.", "org.jetbrains:annotations:", "org.jspecify:", "com.google.guava:listenablefuture:")
        val others = libraries.get().filter { lib -> allowed.none(lib::startsWith) }
        check(others.isEmpty()) { "Not allowed in Filex: $others" }
    }
}
tasks.named("preBuild") { dependsOn(checkPrivacy) }
