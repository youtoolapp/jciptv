import java.util.Properties

plugins {
    id("com.android.application")
    kotlin("plugin.compose")
}

val keys = Properties().apply { rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    namespace = "app.jciptv"
    compileSdk = 37
    buildFeatures { buildConfig = true }
    defaultConfig { applicationId = "app.jciptv"; minSdk = 24; targetSdk = 36; versionName = providers.gradleProperty("jciptv.version").get(); versionCode = versionName!!.split('.').let { (a, b, c) -> a.toInt() * 10_000 + b.toInt() * 100 + c.toInt() } }
    signingConfigs { if (keys.isNotEmpty()) create("own") { storeFile = rootProject.file(keys.getProperty("file")); storePassword = keys.getProperty("password"); keyAlias = "jciptv"; keyPassword = keys.getProperty("password") } }
    buildTypes {
        release { isMinifyEnabled = true; isShrinkResources = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "rules.pro"); signingConfig = signingConfigs.findByName("own") ?: signingConfigs.getByName("debug") }
        debug { applicationIdSuffix = ".debug" }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    packaging { resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/versions/**") }
}

dependencies {
    implementation(project(":shared"))
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.work:work-runtime:2.12.0")
    // Kept in step with the FFmpeg add-on below, which must match exactly.
    val media3 = "1.9.0"
    for (m in listOf("exoplayer", "exoplayer-hls", "datasource-okhttp", "ui")) implementation("androidx.media3:media3-$m:$media3")
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.9.0+1")
}
