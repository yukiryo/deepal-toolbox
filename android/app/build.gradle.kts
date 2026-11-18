plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val signingFile = rootProject.file("../work/tools/android-app-signing/signing.json")
val signingValues = signingFile.readText()
val releaseStoreFile = file(Regex("\"KeyStore\"\\s*:\\s*\"([^\"]+)\"").find(signingValues)!!.groupValues[1].replace("\\\\", "\\"))
val releaseStorePassword = Regex("\"Password\"\\s*:\\s*\"([^\"]+)\"").find(signingValues)!!.groupValues[1]
val releaseKeyAlias = Regex("\"Alias\"\\s*:\\s*\"([^\"]+)\"").find(signingValues)!!.groupValues[1]

android {
    namespace = "dev.deepal.toolbox"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.deepal.toolbox"
        minSdk = 26
        targetSdk = 36
        versionCode = 35
        versionName = "0.5.0"
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    signingConfigs {
        create("release") {
            storeFile = releaseStoreFile
            storePassword = releaseStorePassword
            keyAlias = releaseKeyAlias
            keyPassword = releaseStorePassword
            storeType = "PKCS12"
            enableV1Signing = false
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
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
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs.useLegacyPackaging = true
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation(files("../deps/shizuku/api-13.1.5.aar"))
    implementation(files("../deps/shizuku/provider-13.1.5.aar"))
    implementation(files("../deps/shizuku/aidl-13.1.5.aar"))
    implementation(files("../deps/shizuku/shared-13.1.5.aar"))
    implementation(files("../deps/hiddenapibypass/hiddenapibypass-6.1.aar"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
