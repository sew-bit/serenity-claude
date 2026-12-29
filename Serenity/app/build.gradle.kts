plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.serenity.lock"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.serenity.lock"
        minSdk = 26
        targetSdk = 34
        versionCode = 16
        versionName = "2.5.3"
    }

    // The key is part of the project, so there is nothing to set up and every
    // build installs over the previous one. Keep the repository private.
    signingConfigs {
        create("release") {
            storeFile = file("serenity.keystore")
            storePassword = "serenity"
            keyAlias = "serenity"
            keyPassword = "serenity"
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        buildConfig = true
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
