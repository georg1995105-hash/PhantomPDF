plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
val rustoreBuild = providers.gradleProperty("rustoreBuild").orNull == "true"
android {
    namespace = "pro.veor.phantompdf"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "pro.veor.phantompdf"
        minSdk = 23
        targetSdk = 36
        versionCode = 13
        versionName = "3.0.0"
        buildConfigField("boolean", "RUSTORE_BUILD", rustoreBuild.toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures { compose = true; buildConfig = true }
    if (rustoreBuild) {
        sourceSets.getByName("debug").manifest.srcFile("src/rustore/AndroidManifest.xml")
        sourceSets.getByName("release").manifest.srcFile("src/rustore/AndroidManifest.xml")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("com.infomaniak.pdfview:android-pdfview:3.2.18")
}
