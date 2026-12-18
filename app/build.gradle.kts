plugins {
    id("com.android.application")
}

val releaseStore = providers.gradleProperty("TWINBRIDGE_KEYSTORE").orNull
    ?: System.getenv("TWINBRIDGE_KEYSTORE")
val releaseStorePassword = providers.gradleProperty("TWINBRIDGE_KEYSTORE_PASSWORD").orNull
    ?: System.getenv("TWINBRIDGE_KEYSTORE_PASSWORD")
val releaseKeyAlias = providers.gradleProperty("TWINBRIDGE_KEY_ALIAS").orNull
    ?: System.getenv("TWINBRIDGE_KEY_ALIAS")
val releaseKeyPassword = providers.gradleProperty("TWINBRIDGE_KEY_PASSWORD").orNull
    ?: System.getenv("TWINBRIDGE_KEY_PASSWORD")

android {
    namespace = "com.twobridge.probe"
    compileSdk = 35
    buildToolsVersion = "35.0.0"

    defaultConfig {
        applicationId = "com.twobridge.probe"
        minSdk = 23
        targetSdk = 34
        versionCode = 12
        versionName = "3.3.0"
    }

    signingConfigs {
        if (releaseStore != null) {
            create("release") {
                storeFile = file(releaseStore)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (releaseStore != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
}
