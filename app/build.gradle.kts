import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val ownKey = rootProject.file("signing.properties")

android {
    namespace = "app.coldshutter"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.coldshutter"
        minSdk = 34
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
    }

    signingConfigs {
        if (ownKey.exists()) create("own") {
            val settings = Properties().apply { ownKey.inputStream().use(::load) }
            storeFile = rootProject.file(settings.getProperty("storeFile"))
            storePassword = settings.getProperty("storePassword")
            keyAlias = settings.getProperty("keyAlias")
            keyPassword = settings.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Falls back to this computer's debug key so a first try works. Make your own key before trusting it: see README.md.
            signingConfig = signingConfigs.findByName("own") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // By default the build adds a list of libraries that only Google can decrypt. Leave it out.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    // Data files from Bouncy Castle for algorithms this app doesn't use.
    packaging { resources { excludes += setOf("org/bouncycastle/**", "META-INF/versions/**", "META-INF/*.kotlin_module", "**/*.kotlin_builtins") } }
}

kotlin {
    compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 }
}

dependencies {
    // The only library, open source under an MIT-style license.
    implementation("org.bouncycastle:bcprov-jdk18on:1.86")
    testImplementation("junit:junit:4.13.2")
}
