plugins {
    id("com.android.application") version "9.5.3" apply false
    id("com.android.kotlin.multiplatform.library") version "9.5.3" apply false
    kotlin("multiplatform") version "2.5.0" apply false
    kotlin("jvm") version "2.5.0" apply false
    kotlin("plugin.compose") version "2.5.0" apply false
    id("org.jetbrains.compose") version "1.12.2" apply false
}
// Windows limits how long a file path can be, so build output can be sent somewhere short with -PshortBuild=C:/path
providers.gradleProperty("shortBuild").orNull?.let { root -> allprojects { layout.buildDirectory = file("$root/${project.name}") } }
