import java.security.MessageDigest
import java.net.URI
import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "pro.veor.phantompdf"
    compileSdk = 36
    buildToolsVersion = "36.0.0"
    defaultConfig {
        applicationId = "pro.veor.phantompdf"
        minSdk = 23
        targetSdk = 36
        versionCode = 8
        versionName = "2.0.1"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.camera:camera-view:1.4.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")
    implementation("com.infomaniak.pdfview:android-pdfview:3.2.18")
}

// The two OCR models are packaged into the APK; no runtime download or network access.
val ocrAssets = layout.buildDirectory.dir("generated/ocrAssets")
val prepareOcrModels = tasks.register("prepareOcrModels") {
    val revision = "87416418657359cb625c412a48b6e1d6d41c29bd"
    val hashes = mapOf(
        "eng.traineddata" to "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2",
        "rus.traineddata" to "e16e5e036cce1d9ec2b00063cf8b54472625b9e14d893a169e2b0dedeb4df225",
        "LICENSE" to "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30"
    )
    inputs.property("modelRevision",revision)
    inputs.property("hashes",hashes)
    outputs.dir(ocrAssets)
    doLast {
        val dir = ocrAssets.get().dir("tessdata").asFile.apply { mkdirs() }
        fun digest(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        for ((name,hash) in hashes) {
            val target = dir.resolve(name)
            if(target.isFile && digest(target)==hash) continue
            val temporary = dir.resolve("$name.tmp")
            try {
                val connection=URI("https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/$revision/$name").toURL().openConnection().apply { connectTimeout=20000;readTimeout=30000 }
                connection.getInputStream().use { input -> temporary.outputStream().use { input.copyTo(it) } }
                check(digest(temporary)==hash) { "OCR model checksum mismatch: $name" }
                check(temporary.renameTo(target))
            } finally { temporary.delete() }
        }
    }
}
android.sourceSets.getByName("main").assets.srcDir(ocrAssets)
tasks.named("preBuild") { dependsOn(prepareOcrModels) }
