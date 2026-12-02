pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven(url = "https://maven.infomaniak.app/releases")
        mavenCentral()
    }
}
rootProject.name = "PhantomPDF"
include(":app")
