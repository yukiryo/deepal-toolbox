plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val releaseSigningRequested = gradle.startParameter.taskNames.any {
    it.substringAfterLast(':') in setOf(
        "assembleRelease", "bundleRelease", "packageRelease", "validateSigningRelease", "installRelease",
        "assemble", "bundle", "build"
    )
}
val signingFile = rootProject.file("../work/tools/android-app-signing/signing.json")
val signingValues = if (releaseSigningRequested && signingFile.isFile) signingFile.readText() else null
val releaseStoreFile = signingValues?.let {
    file(Regex("\"KeyStore\"\\s*:\\s*\"([^\"]+)\"").find(it)!!.groupValues[1].replace("\\\\", "\\"))
}
val releaseStorePassword = signingValues?.let {
    Regex("\"Password\"\\s*:\\s*\"([^\"]+)\"").find(it)!!.groupValues[1]
}
val releaseKeyAlias = signingValues?.let {
    Regex("\"Alias\"\\s*:\\s*\"([^\"]+)\"").find(it)!!.groupValues[1]
}

android {
    namespace = "dev.deepal.toolbox"
    compileSdk = 36

    defaultConfig {
        applicationId = "dev.deepal.toolbox"
        minSdk = 26
        targetSdk = 36
        versionCode = 102
        versionName = "2.6.0"
        manifestPlaceholders["appLabel"] = "深蓝L06工具箱"
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    signingConfigs {
        if (releaseStoreFile != null && releaseStorePassword != null && releaseKeyAlias != null) {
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
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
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
        viewBinding = false
    }

    packaging {
        jniLibs.useLegacyPackaging = true
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

androidComponents {
    beforeVariants(selector().withBuildType("debug")) { variant ->
        variant.enable = false
    }
}

if (android.buildTypes.getByName("release").signingConfig == null) {
    tasks.configureEach {
        if (name == "packageRelease" || name == "packageReleaseBundle") {
            doFirst { error("缺少发行签名，已停止打包。仅运行宿主测试请使用 :app:testReleaseUnitTest。") }
        }
    }
}

dependencies {
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.dynamicanimation:dynamicanimation:1.0.0")
    implementation("androidx.drawerlayout:drawerlayout:1.2.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation(files("../deps/shizuku/api-13.1.5.aar"))
    implementation(files("../deps/shizuku/provider-13.1.5.aar"))
    implementation(files("../deps/shizuku/aidl-13.1.5.aar"))
    implementation(files("../deps/shizuku/shared-13.1.5.aar"))
    implementation(files("../deps/hiddenapibypass/hiddenapibypass-6.1.aar"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
