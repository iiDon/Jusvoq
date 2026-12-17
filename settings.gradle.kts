pluginManagement {
    repositories {
        google {
            // Kotlin build plugins are published to Maven Central.
            content { excludeGroup("org.jetbrains.kotlin") }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "Jusvoq"
include(":app")
if (providers.gradleProperty("withFixture").isPresent) {
    include(":fixture")
    project(":fixture").projectDir = file("tools/sidetest-page")
    include(":notifydemo")
    project(":notifydemo").projectDir = file("tools/notify-demo")
}
