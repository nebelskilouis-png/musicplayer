// Thingol – eigenes Gradle-Projekt, unabhängig von Flutter.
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
rootProject.name = "thingol"
include(":app")
