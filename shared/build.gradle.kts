import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform")
    kotlin("plugin.compose")
    id("org.jetbrains.compose")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    android {
        namespace = "app.jciptv.shared"
        compileSdk = 37
        minSdk = 23
        compilerOptions { jvmTarget = JvmTarget.JVM_17 }
    }
    jvm("desktop") { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }

    sourceSets {
        // Everything is shared: Android and Windows both run this code on a JVM.
        val jvmShared by creating {
            dependsOn(commonMain.get())
            dependencies {
                api(compose.runtime); api(compose.foundation); api(compose.ui)
                api("org.jetbrains.compose.material3:material3:1.9.0")
                api("org.jetbrains.compose.material:material-icons-extended:1.7.3")
                api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
                api("com.squareup.okhttp3:okhttp:5.5.1")
                api("com.google.code.gson:gson:2.11.0")
                api("androidx.sqlite:sqlite-bundled:2.7.1")
                api("io.coil-kt.coil3:coil-compose:3.6.3")
                api("io.coil-kt.coil3:coil-network-okhttp:3.6.3")
                implementation("com.google.zxing:core:3.5.3")
            }
        }
        androidMain { dependsOn(jvmShared) }
        val desktopMain by getting { dependsOn(jvmShared) }
        val desktopTest by getting { dependencies { implementation(kotlin("test")); implementation(compose.desktop.currentOs) } }
    }
}
