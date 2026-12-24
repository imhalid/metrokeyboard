import java.util.Properties

plugins {
    id("com.android.application")
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.metrokeyboard"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.imhalid.tiletype"
        minSdk = 26
        targetSdk = 36
        versionCode = 3
        versionName = "1.0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // the translator's native library is the only one: no 32-bit x86 phones are left to carry it for
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }
    packaging {
        // compressed in the APK: the sideload build carries every ABI
        jniLibs.useLegacyPackaging = true
    }

    signingConfigs {
        create("release") {
            val sf = keystoreProps.getProperty("storeFile")
            if (!sf.isNullOrBlank()) {
                storeFile = rootProject.file(sf)
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    // Two skin flavours (`metro` = TileType Keyboard, `channel` = Channel Keyboard) x two
    // distribution flavours (`play` = Play Store without READ_SMS, `direct` = GitHub sideload with
    // optional SMS OTP reading).
    flavorDimensions += listOf("skin", "dist")
    productFlavors {
        create("metro") {
            dimension = "skin"
        }
        create("channel") {
            dimension = "skin"
            applicationIdSuffix = ".channel"
        }
        create("play") {
            dimension = "dist"
        }
        create("direct") {
            dimension = "dist"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = if (!keystoreProps.getProperty("storeFile").isNullOrBlank()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    androidResources {
        // tinyfix lexicon.bin / morph.bin / context.tfx are memory-mapped from the APK (TinyfixAssets.map)
        noCompress += listOf("txt", "bin", "tfx")
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    // sign-in chips from the autofill service in the bar (Android 11+ inline suggestions)
    implementation("androidx.autofill:autofill:1.1.0")
    // Turkish <-> English translation on the phone (off by default; its model is downloaded from the settings)
    implementation("com.google.mlkit:translate:17.0.3")
    testImplementation("junit:junit:4.13.2")
}
