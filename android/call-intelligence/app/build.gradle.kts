plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.kapt")
}

val releaseStore = providers.environmentVariable("SHVYA_ANDROID_KEYSTORE").orNull
val releaseStorePassword = providers.environmentVariable("SHVYA_ANDROID_STORE_PASSWORD").orNull
val releaseAlias = providers.environmentVariable("SHVYA_ANDROID_KEY_ALIAS").orNull
val releaseKeyPassword = providers.environmentVariable("SHVYA_ANDROID_KEY_PASSWORD").orNull
val releaseSigningValues = listOf(releaseStore, releaseStorePassword, releaseAlias, releaseKeyPassword)
val releaseSigningAvailable = releaseSigningValues.all { !it.isNullOrBlank() }
require(releaseSigningAvailable || releaseSigningValues.all { it.isNullOrBlank() }) {
    "Configure all four SHVYA_ANDROID signing environment variables, or leave all unset for an unsigned verification build."
}

android {
    namespace = "com.shvya.callintelligence"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.shvya.callintelligence.mobile"
        minSdk = 23
        targetSdk = 35
        // New signing identity: installs alongside earlier SHVYA packages.
        // Preserve this package and signing key for subsequent in-place updates.
        versionCode = 12
        versionName = "1.8"

        buildConfigField(
            "String",
            "SHVYA_BASE_URL",
            "\"https://shvya-ai.in/\""
        )
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        if (releaseSigningAvailable) {
            create("shvyaRelease") {
                storeFile = file(releaseStore!!)
                storePassword = releaseStorePassword
                keyAlias = releaseAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".preview"
        }
        release {
            isMinifyEnabled = false
            signingConfig = if (releaseSigningAvailable) signingConfigs.getByName("shvyaRelease") else null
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

    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

dependencies {
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.81")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-ktx:1.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    kapt("androidx.room:room-compiler:2.6.1")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
