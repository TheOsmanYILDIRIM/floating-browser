plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.osman.floatingbrowser"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.osman.floatingbrowser"
        minSdk = 26
        targetSdk = 35
        val buildNumber = (System.getenv("APP_VERSION_CODE") ?: "1").toInt()
        versionCode = buildNumber
        versionName = "1.0." + (buildNumber - 1)
        val v2Test = System.getenv("FB_V2_TEST") == "1"
        if (v2Test) applicationId = "com.osman.floatingbrowser.v2test"
        manifestPlaceholders["fbAppLabel"] = if (v2Test) "Floating Browser V2 Test" else "Floating Browser"
        ndk { abiFilters += "arm64-v8a" }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildFeatures { compose = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    val keyPath = System.getenv("SIGNING_KEY_PATH")
    val signingPassword = System.getenv("SIGNING_PASSWORD")
    if (!keyPath.isNullOrBlank() && !signingPassword.isNullOrBlank()) {
        signingConfigs {
            create("persistent") {
                storeFile = file(keyPath)
                storePassword = signingPassword
                keyAlias = "floating-browser"
                keyPassword = signingPassword
            }
        }
    }
    buildTypes {
        debug { ndk { abiFilters.clear(); abiFilters += listOf("arm64-v8a","x86_64") } }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (signingConfigs.findByName("persistent") != null) signingConfig = signingConfigs.getByName("persistent")
        }
    }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel:2.8.7")
    implementation("androidx.savedstate:savedstate:1.2.1")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("com.google.re2j:re2j:1.7")
    implementation("org.apache.commons:commons-text:1.15.0")
    testImplementation("org.json:json:20240303")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}

// Preserve full assertion evidence in CI; never suppress a failed test.
tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showCauses = true
        showStackTraces = true
    }
}
