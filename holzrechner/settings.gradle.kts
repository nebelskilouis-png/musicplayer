// Holzrechner-App – eigenes Gradle-Projekt, unabhängig von Flutter.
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
rootProject.name = "holzrechner"
include(":app")
