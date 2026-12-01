// Zinkenrechner-App – eigenes Gradle-Projekt, unabhängig von Flutter.
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "zinken"
include(":app")
