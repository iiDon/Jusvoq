buildscript {
    // Resolve the implementation directly so a missing plugin marker cannot block configuration.
    val kotlinVersion = "2.5.0"
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlinVersion")
        classpath("org.jetbrains.kotlin:compose-compiler-gradle-plugin:$kotlinVersion")
    }
}
plugins {
    id("com.android.application") version "9.5.3" apply false
}
