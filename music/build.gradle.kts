plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// myTV Music: Music Assistant on the TV, as an app of its own. myTV needs nothing from it; its rows reach the home
// screen the way any app's do, as preview channels.
android {
    namespace = "com.vwillcox.mytv.music"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.vwillcox.mytv.music"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    signingConfigs {
        // The key myTV is signed with (see app/build.gradle.kts), so myTV takes this for one of the owner's own apps.
        getByName("debug") {
            val key = File(System.getProperty("user.home"), ".android/debug.keystore")
            if (key.exists()) storeFile = key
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

    // myTV's typeface, read from where myTV keeps it rather than copied.
    sourceSets["main"].assets.directories.add("../app/src/main/res/font")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/nanohttpd/**", "META-INF/versions/9/OSGI-INF/**", "org/bouncycastle/**/*.properties")
    }
}

dependencies {
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.tvprovider)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)

    implementation(libs.coil.compose)
    implementation(libs.coil.okhttp)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.zxing.core)
    implementation(libs.nanohttpd)
    // X25519 for Sendspin's encryption, which Android has only had since 13.
    implementation(libs.bouncycastle)

    testImplementation(libs.junit)
}
