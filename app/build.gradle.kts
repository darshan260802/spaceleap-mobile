import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
}

/** Not in the repository. Without it a release is signed with this machine's debug key, which can't update other copies. */
val signing = rootProject.file("keystore.properties").takeIf(File::exists)?.let { file -> Properties().apply { file.inputStream().use(::load) } }

android {
    namespace = "app.spaceleap"
    compileSdk { version = release(37) { minorApiLevel = 1 } }

    defaultConfig {
        applicationId = "app.spaceleap.mobile"
        minSdk = 34
        targetSdk = 36
        versionCode = 5
        versionName = "0.4.0"
        // Every phone with Android 14 has this one. `-Pemulator` adds the one emulators on a computer need, and 20 MB.
        ndk { abiFilters += listOfNotNull("arm64-v8a", "x86_64".takeIf { providers.gradleProperty("emulator").isPresent }) }
    }

    signingConfigs {
        if (signing != null) create("release") {
            storeFile = rootProject.file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    // Mapped from the APK as it is, so only the rows in use are read.
    androidResources { noCompress += "bin" }
    testOptions.unitTests.isIncludeAndroidResources = true
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1,versions/**}" }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.coroutines.android)
    implementation(libs.okhttp)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime)
    implementation(libs.core.ktx)
    implementation(libs.javascript.engine)
    implementation(libs.onnx.runtime)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.robolectric)
    testImplementation(libs.compose.test)
    debugImplementation(libs.compose.test.manifest)
}
