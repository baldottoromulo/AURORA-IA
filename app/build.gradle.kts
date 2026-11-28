plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "br.com.auroraia.assistente"
    compileSdk = 35

    defaultConfig {
        applicationId = "br.com.auroraia.assistente"
        minSdk = 26
        targetSdk = 35
        versionCode = 5
        versionName = "0.3.2"
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("AURORA_KEYSTORE_PATH")
            storeFile = if (keystorePath.isNullOrBlank()) null else file(keystorePath)
            storePassword = System.getenv("AURORA_KEYSTORE_PASSWORD")
            keyAlias = System.getenv("AURORA_KEY_ALIAS")
            keyPassword = System.getenv("AURORA_KEYSTORE_PASSWORD")
        }
    }

    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
        }
    }

    buildFeatures {
        viewBinding = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.18.0")
}
