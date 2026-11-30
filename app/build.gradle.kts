plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toInt()

android {
    namespace = "tv.latentdiffusion.launcher"
    compileSdk = 35

    defaultConfig {
        applicationId = "tv.latentdiffusion.launcher"
        minSdk = 33
        targetSdk = 35
        versionCode = buildNumber
        versionName = "0.1.$buildNumber"
    }

    // A fixed key so each new build installs over the old one (keeps your slots).
    // This is a personal sideload key, not a Play Store key.
    signingConfigs {
        create("kade") {
            storeFile = file("app-signing.keystore")
            storePassword = "kadelauncher"
            keyAlias = "kade"
            keyPassword = "kadelauncher"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("kade")
        }
        debug {
            signingConfig = signingConfigs.getByName("kade")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}
