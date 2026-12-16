pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "Jusvoq"
include(":app")
if (providers.gradleProperty("withFixture").isPresent) {
    include(":fixture")
    project(":fixture").projectDir = file("tools/sidetest-page")
}
