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
        versionCode = 14
        versionName = "3.0.1"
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
    implementation("androidx.camera:camera-core:1.6.2")
    implementation("androidx.camera:camera-camera2:1.6.2")
    implementation("androidx.camera:camera-lifecycle:1.6.2")
    implementation("androidx.camera:camera-view:1.6.2")
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("com.infomaniak.pdfview:android-pdfview:3.2.18")
}

val officeAssets = layout.buildDirectory.dir("generated/office/assets")
val officeProject = rootProject.file("office-engine")
val installOffice = tasks.register<Exec>("installOfficeEngine") {
    workingDir(officeProject)
    commandLine("npm", "ci", "--ignore-scripts", "--no-audit", "--no-fund")
    inputs.files(officeProject.resolve("package-lock.json"), officeProject.resolve("package.json"))
    outputs.dir(officeProject.resolve("node_modules"))
}
val prepareOffice = tasks.register<Exec>("prepareOfficeAssets") {
    dependsOn(installOffice)
    workingDir(officeProject)
    commandLine("node", "prepare.mjs", officeAssets.get().asFile.absolutePath)
    inputs.files(officeProject.resolve("package-lock.json"), officeProject.resolve("package.json"), officeProject.resolve("prepare.mjs"))
    outputs.dir(officeAssets)
}
android.sourceSets.getByName("main").assets.srcDir(officeAssets)
tasks.named("preBuild") { dependsOn(prepareOffice) }
