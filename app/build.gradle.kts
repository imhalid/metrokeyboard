import java.security.MessageDigest

plugins {
    id("com.android.application")
}

// sherpa-onnx (Apache-2.0), the speech recogniser for voice typing: the official AAR of the
// k2-fsa/sherpa-onnx v2.0.4 GitHub release, vendored as is and checked before every build.
// It keeps ONNX Runtime as its own libonnxruntime.so.
val sherpaAar = file("libs/sherpa-onnx-2.0.4.aar")
val sherpaSha256 = "1a0408dd0b315e20c2f7a340476c56e5581e923f44e0dc38e9f7750640905efc"

val verifySherpaAar by tasks.registering {
    val aar = sherpaAar
    val expected = sherpaSha256
    inputs.file(aar)
    doLast {
        val md = MessageDigest.getInstance("SHA-256")
        aar.inputStream().use { input ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        val actual = md.digest().joinToString("") { "%02x".format(it) }
        check(actual == expected) { "${aar.name}: SHA-256 $actual, expected $expected" }
    }
}
tasks.named("preBuild") { dependsOn(verifySherpaAar) }

android {
    namespace = "com.metrokeyboard"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.metrokeyboard"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // voice typing's native code is shipped for 64-bit ARM only; `-Pemulator` adds x86_64 for
        // testing on an x86_64 emulator (ONNX Runtime's arm64 code crashes under its ARM translation)
        ndk {
            abiFilters += "arm64-v8a"
            if (providers.gradleProperty("emulator").isPresent) abiFilters += "x86_64"
        }
    }

    // Two apps from one code base: every feature is shared, only the look differs. `metro` is the
    // Windows Phone keyboard; `channel` dresses the same keyboard in a bright console-menu style
    // (pinstriped silver, rounded tiles, a curved bottom bar). The flag is com.metrokeyboard.ui.Skin.
    flavorDimensions += "skin"
    productFlavors {
        create("metro") {
            dimension = "skin"
        }
        create("channel") {
            dimension = "skin"
            applicationIdSuffix = ".channel"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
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
    packaging {
        jniLibs {
            // the C and C++ APIs of sherpa-onnx; the Kotlin API only needs libsherpa-onnx-jni.so
            excludes += listOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(files(sherpaAar))
    // sign-in chips from the autofill service in the bar (Android 11+ inline suggestions)
    implementation("androidx.autofill:autofill:1.1.0")
    testImplementation("junit:junit:4.13.2")
}
