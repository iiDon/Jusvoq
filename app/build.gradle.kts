plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "app.jusvoq.android"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "app.jusvoq.android"
        minSdk = 30 // AccessibilityService.takeScreenshot and IME enter need Android 11
        targetSdk = 36
        versionCode = 39
        versionName = "0.2.0-alpha38"
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20261213")
}

// EvaluationContractTest compares this file with the app, so an edit to it alone must run the tests again.
tasks.withType<Test>().configureEach {
    inputs.files(rootProject.file("tools/evaluation/app_request.json")).withPathSensitivity(PathSensitivity.NONE)
}
