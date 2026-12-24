buildscript {
    dependencies {
        // AGP has built-in Kotlin; this picks a compiler matching the Compose plugin.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.20")
    }
}
plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.20" apply false
}
