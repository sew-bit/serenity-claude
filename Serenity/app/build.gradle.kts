plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The release key comes from the environment (GitHub Secrets in CI).
// It is never stored in the repository. See docs/RELEASE.md.
val keystorePath: String? = System.getenv("SERENITY_KEYSTORE_FILE")
val keystorePassword: String? = System.getenv("SERENITY_KEYSTORE_PASSWORD")

android {
    namespace = "com.serenity.lock"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.serenity.lock"
        minSdk = 26
        targetSdk = 34
        versionCode = 14
        versionName = "2.5.1"
    }

    signingConfigs {
        if (keystorePath != null) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = keystorePassword
                keyAlias = "serenity"
                // keytool's default PKCS12 store uses one password for both.
                keyPassword = keystorePassword
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            signingConfig = signingConfigs.findByName("release")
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
