import java.io.File
import org.gradle.api.GradleException

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Stable signing key. This keystore is committed to the repo so every build
// (local and CI) signs with the SAME key. Without it, each GitHub Actions run
// generates a fresh random debug key, and installing a newer build over an
// older one fails with "App not installed" (signature mismatch).
val signingStoreFile = rootProject.file("serenity-release.jks")
val signingStorePassword = "serenity-dev"
val signingKeyAlias = "serenity"
val signingKeyPassword = "serenity-dev"

if (!signingStoreFile.exists()) {
    val keytool = System.getenv("JAVA_HOME")
        ?.let { File(it, "bin/keytool") }
        ?: File(System.getProperty("java.home"), "bin/keytool")
    val cmd = listOf(
        keytool.absolutePath,
        "-genkeypair", "-v",
        "-keystore", signingStoreFile.absolutePath,
        "-alias", signingKeyAlias,
        "-keyalg", "RSA", "-keysize", "2048",
        "-validity", "10000",
        "-storepass", signingStorePassword,
        "-keypass", signingKeyPassword,
        "-dname", "CN=Serenity Dev, OU=Dev, O=Serenity, L=City, ST=State, C=US"
    )
    val p = ProcessBuilder(cmd).start()
    p.waitFor()
    if (p.exitValue() != 0 || !signingStoreFile.exists()) {
        throw GradleException("Failed to generate signing keystore $signingStoreFile")
    }
}

android {
    namespace = "com.serenity.lock"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.serenity.lock"
        minSdk = 26
        targetSdk = 34
        versionCode = 12
        versionName = "2.4.1"
    }

    signingConfigs {
        create("release") {
            storeFile = signingStoreFile
            storePassword = signingStorePassword
            keyAlias = signingKeyAlias
            keyPassword = signingKeyPassword
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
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
