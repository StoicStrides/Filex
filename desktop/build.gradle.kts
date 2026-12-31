import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
}

val number = System.getenv("GITHUB_RUN_NUMBER") ?: "1"

// The engine and the look are the same files that the phone app is built from.
sourceSets.main {
    kotlin.srcDirs("../shared/core", "../shared/ui", "../shared/far")
    resources.srcDir("../shared/news")
}

dependencies {
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation("org.json:json:20250517")
    // Tells Tor what to do, over a connection inside this computer. From the makers of the phone's Tor library.
    implementation("info.guardianproject:jtorctl:0.4.5.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    testImplementation("junit:junit:4.13.2")
    @OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
    testImplementation(compose.desktop.uiTestJUnit4)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
tasks.test { jvmArgs("--enable-native-access=ALL-UNNAMED", "--add-exports=java.desktop/sun.awt=ALL-UNNAMED") }
kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

compose.desktop.application {
    mainClass = "app.filex.desktop.MainKt"
    jvmArgs("--enable-native-access=ALL-UNNAMED", "--add-exports=java.desktop/sun.awt=ALL-UNNAMED", "-Djava.net.preferIPv4Stack=true", "-Xmx1g", "-Dfilex.version=0.5.$number")
    nativeDistributions {
        targetFormats(TargetFormat.Msi)
        packageName = "Filex"
        packageVersion = "0.5.$number"
        description = "Swap files with your phone"
        vendor = "Filex"
        // Tor is in there, for Windows. Run .github/get-tor.sh first, or do without long distance.
        appResourcesRootDir.set(project.layout.projectDirectory.dir("resources"))
        modules("java.desktop", "java.logging", "jdk.unsupported", "jdk.crypto.ec")
        windows {
            iconFile.set(project.file("icons/filex.ico"))
            // Installs for this person only, so it doesn't need an administrator.
            perUserInstall = true
            menu = true
            // One on the desktop would come back with every update.
            shortcut = false
            // Lets a newer version replace the one that's installed. Must never change.
            upgradeUuid = "5d0c7f0e-2d5b-4a0c-9a53-6a7c1f6e8b21"
        }
    }
}

extra["shipped"] = "runtimeClasspath"
apply(from = rootProject.file("gradle/privacy.gradle.kts"))
tasks.named("compileKotlin") { dependsOn("checkPrivacy") }
