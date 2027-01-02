import java.security.KeyStore
import java.security.MessageDigest
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Firebase hanya aktif bila google-services.json ada; tanpanya app tetap bisa dibuild.
if (file("google-services.json").exists()) apply(plugin = "com.google.gms.google-services")

// Login Google butuh SHA-1 kunci APK didaftarkan di Firebase; ditampilkan di log dan Summary GitHub Actions
runCatching {
    val keys = KeyStore.getInstance("pkcs12")
    file("debug.p12").inputStream().use { keys.load(it, "android".toCharArray()) }
    val sha1 = MessageDigest.getInstance("SHA-1").digest(keys.getCertificate("potatube").encoded)
        .joinToString(":") { "%02X".format(it) }
    println("SHA-1 untuk Firebase: $sha1")
    System.getenv("GITHUB_STEP_SUMMARY")?.let { File(it).appendText("SHA-1 untuk Firebase: `$sha1`\n") }
}

android {
    namespace = "com.potatube.app"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.potatube.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 380
        versionName = "3.8.0.beta"
    }
    // Kunci debug tetap, supaya APK baru bisa menimpa yang lama tanpa uninstall
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.p12")
            storeType = "pkcs12"
            storePassword = "android"
            keyAlias = "potatube"
            keyPassword = "android"
        }
    }
    // APK publik (bukan debug); kunci sama agar bisa menimpa versi lama tanpa uninstall
    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures { compose = true }
    packaging {
        resources.excludes += setOf("META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES", "META-INF/INDEX.LIST", "META-INF/versions/9/OSGI-INF/MANIFEST.MF")
    }
}

kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")

    implementation(platform("androidx.compose:compose-bom:2025.12.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended:1.7.8")
    implementation("androidx.activity:activity-compose:1.11.0")
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")

    val media3 = "1.8.0"
    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-ui:$media3")
    implementation("androidx.media3:media3-database:$media3")
    implementation("androidx.media3:media3-datasource-cronet:$media3")
    implementation("com.google.android.gms:play-services-cronet:18.1.0")

    implementation("com.github.teamnewpipe:NewPipeExtractor:v0.27.2")
    implementation("io.coil-kt.coil3:coil-compose:3.3.0")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.3.0")

    implementation(platform("com.google.firebase:firebase-bom:35.3.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore") {
        // Firestore 27 ikut menerbitkan library tes sebagai dependensi runtime
        exclude(group = "com.google.truth")
        exclude(group = "junit")
        exclude(group = "org.mockito")
        exclude(group = "com.fasterxml.jackson.core", module = "jackson-databind")
    }
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.2")

    // Login Google
    implementation("com.google.android.gms:play-services-auth:21.5.1")
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.5.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")
}
