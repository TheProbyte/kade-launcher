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
    // If the repo has signing secrets (see README → "Private signing key"), the build uses that
    // private key; otherwise it falls back to the shared key committed here.
    fun env(name: String) = System.getenv(name)?.takeIf { it.isNotBlank() }
    signingConfigs {
        create("kade") {
            val own = env("KADE_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }
            storeFile = own ?: file("app-signing.keystore")
            storePassword = if (own != null) env("KADE_KEYSTORE_PASSWORD") else "kadelauncher"
            keyAlias = if (own != null) env("KADE_KEY_ALIAS") ?: "kade" else "kade"
            keyPassword = if (own != null) env("KADE_KEY_PASSWORD") ?: env("KADE_KEYSTORE_PASSWORD") else "kadelauncher"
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

dependencies {
    // On-phone subject finder (Google Play services) for tucking the clock behind the photo's subject.
    implementation("com.google.android.gms:play-services-mlkit-subject-segmentation:16.0.0-beta1")
}
