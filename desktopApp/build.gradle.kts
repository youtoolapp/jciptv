import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    kotlin("jvm")
    kotlin("plugin.compose")
    id("org.jetbrains.compose")
}

kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.11.0")
    implementation("uk.co.caprica:vlcj:4.12.1")
    implementation("net.java.dev.jna:jna-platform:5.17.0")
}

// The same fonts and icon as the Android app, kept in one place.
tasks.processResources {
    from(rootProject.file("androidApp/src/main/res/font")) { into("font") }
    from(rootProject.file("assets/icon.png"))
}

compose.desktop.application {
    mainClass = "app.jciptv.MainKt"
    // Many VPNs carry only IPv4, so IPv6 could slip around them. Java only obeys this if it is there from the very start.
    jvmArgs("-Djciptv.version=${providers.gradleProperty("jciptv.version").get()}", "-Djava.net.preferIPv4Stack=true", "-Xmx1g", "-XX:+UseZGC", "-XX:+ZGenerational")
    nativeDistributions {
        targetFormats(TargetFormat.AppImage)
        packageName = "JCIPTV"; packageVersion = "1.0.0"; description = "JCIPTV"
        modules("java.sql", "java.naming", "java.management", "jdk.httpserver", "jdk.unsupported", "jdk.crypto.ec", "jdk.crypto.mscapi", "jdk.localedata")
        appResourcesRootDir = layout.projectDirectory.dir("vlc")
        windows { iconFile = rootProject.file("assets/icon.ico") }
    }
}

dependencies { testImplementation(kotlin("test")); testImplementation(compose.desktop.uiTestJUnit4) }
tasks.test {
    workingDir = rootDir
    outputs.upToDateWhen { false }
    systemProperty("java.net.preferIPv4Stack", "true")
    providers.gradleProperty("shots").orNull?.let { systemProperty("jciptv.shots", it) }
    testLogging { showStandardStreams = true; exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
