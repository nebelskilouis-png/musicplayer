plugins {
    id("com.android.application")
}

android {
    namespace = "de.schreiner.zinken"
    compileSdk = 36

    defaultConfig {
        applicationId = "de.schreiner.zinken"
        minSdk = 24
        targetSdk = 35
        versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = "1.0"
    }

    signingConfigs {
        getByName("debug") {
            val ci = rootProject.file("ci-debug.keystore")
            if (ci.exists()) {
                storeFile = ci
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}
