plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val otaKeystore = providers.environmentVariable("DUDUFIX_OTA_KEYSTORE")

android {
    namespace = "com.dudufix.cockpit"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.dudufix.cockpit"
        minSdk = 28
        targetSdk = 35
        versionCode = 45
        versionName = "1.1.10-fyt7862s"
        buildConfigField("boolean", "VOICE_TRIAL", "false")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        otaKeystore.orNull?.takeIf { it.isNotBlank() }?.let { path ->
            create("ota") {
                storeFile = file(path)
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        debug {
            ndk {
                abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
            }
        }
        release {
            ndk {
                abiFilters += listOf("arm64-v8a", "armeabi-v7a")
            }
            isDebuggable = false
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("ota") ?: signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        create("kwsTrial") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            // Both editions replace the same app, including at equal versionCode.
            versionNameSuffix = "-voice.11"
            buildConfigField("boolean", "VOICE_TRIAL", "true")
        }
        // The old PIP updater checks the archive version name as well as the
        // manifest and URL. Run Stable, including its normal OTA client, after install.
        create("pipMigration") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            versionNameSuffix = "-pip-diagnostics"
        }
    }

    // Use the original VAD + Zipformer wake path outside the voice experiment.
    listOf("debug", "release", "pipMigration").forEach { type ->
        sourceSets.getByName(type).apply {
            java.srcDir("src/standard/java")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            excludes += setOf("**/libsherpa-onnx-c-api.so", "**/libsherpa-onnx-cxx-api.so")
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(files("libs/sherpa-onnx-2.0.3.aar"))
    val composeBom = platform("androidx.compose:compose-bom:2025.02.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")

    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("com.google.zxing:core:3.5.3")

    testImplementation("junit:junit:4.13.2")
}
