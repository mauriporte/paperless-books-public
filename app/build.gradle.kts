import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val local = Properties().apply { rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) } }

android {
    namespace = "me.mauri.books"
    compileSdk = 35
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        applicationId = "me.mauri.paperlessbooks"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.1"
        // the A.R.T. shared accent: the master overlay's URL and token, in local.properties (git-ignored)
        buildConfigField("String", "OVERLAY_MASTER", "\"${local.getProperty("overlay.master", "")}\"")
        buildConfigField("String", "OVERLAY_TOKEN", "\"${local.getProperty("overlay.token", "")}\"")
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.security:security-crypto:1.1.0-alpha06") // token + Cloudflare secrets, encrypted at rest
    implementation("com.github.junrar:junrar:7.5.5") // CBR comics (RAR4)
    testImplementation("junit:junit:4.13.2")
    // reader gesture test (pinch zoom) on an emulator
    androidTestImplementation(platform("androidx.compose:compose-bom:2024.10.01"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation("androidx.test:runner:1.6.2")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
