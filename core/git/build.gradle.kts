import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Integrasi Git/GitHub (Tahap 9): Kotlin/JVM murni di atas JGit sehingga seluruh logika bisa diuji di JVM
// terhadap repository sungguhan (bare repo lokal). Hal yang butuh Android (pembungkus token dengan Android
// Keystore) hanya mengimplementasikan PasswordProtector dari :core:signing di modul :app.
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
    implementation(project(":domain"))
    // Hanya untuk antarmuka PasswordProtector (pembungkus rahasia kecil) yang sama dengan keystore.
    implementation(project(":core:signing"))
    // JGit 6.6.x: jalur yang kompatibel dengan Android (minSdk 26); JGit 7 butuh Java 17 penuh.
    implementation(libs.jgit)
    implementation(libs.slf4j.api)

    testImplementation(libs.junit)
}
