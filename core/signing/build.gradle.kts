import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Penandatanganan APK/AAB dan pengelolaan keystore: Kotlin/JVM murni (tanpa Android) agar semua logika
// kripto dan format file bisa diuji di JVM. Bagian yang memerlukan Android (pembungkus password dengan
// Android Keystore) berada di modul :app dan hanya mengimplementasikan antarmuka PasswordProtector.
plugins {
    id("java-library")
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // Pustaka penandatangan APK resmi (dipakai AGP dan apksigner): skema v1/v2/v3 dan verifikasinya.
    implementation(libs.apksig)

    testImplementation(libs.junit)
}
