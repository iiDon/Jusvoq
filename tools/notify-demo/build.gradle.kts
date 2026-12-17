plugins {
    id("com.android.application")
}
android {
    namespace = "app.jusvoq.notifydemo"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "app.jusvoq.notifydemo"
        minSdk = 30
        targetSdk = 36
    }
}
