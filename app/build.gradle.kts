plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.tribackup.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.tribackup.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 13
        versionName = "0.4.0"
        // TDLib (Telegram's library, for backups straight to Telegram) is built for 64-bit ARM only
        ndk { abiFilters += "arm64-v8a" }
    }

    signingConfigs {
        // Development key committed to the repo so every CI build can update the
        // previously installed APK. Replace with a private key before publishing.
        create("dev") {
            storeFile = file("dev.keystore")
            storePassword = "tribackup"
            keyAlias = "dev"
            keyPassword = "tribackup"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("dev")
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("dev")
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
        aidl = true
        buildConfig = true
    }
    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
        // TDLib's native library stays uncompressed and aligned for 16 KB memory pages (Android 15)
        jniLibs.useLegacyPackaging = false
    }

    // ScreenshotTest draws the screens on the build machine and saves them as pictures
    testOptions.unitTests {
        isIncludeAndroidResources = true
        all {
            it.systemProperty("roborazzi.test.record", "true")
            it.maxHeapSize = "3g"
        }
    }

    // TDLib, built by tdlib/build.sh (CI caches it); arm64 phones only
    sourceSets["main"].jniLibs.srcDir("../tdlib/out/jniLibs")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.documentfile)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    implementation(libs.okhttp)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    implementation(libs.kotlinx.serialization.json)
    implementation("com.github.luben:zstd-jni:1.5.6-8@aar")
    // TDLib's Java side (Client, TdApi), compiled by tdlib/build.sh
    implementation(files("../tdlib/out/tdlib.jar"))
    implementation(libs.zxing.core)

    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}
