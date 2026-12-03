import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

// Dedicated A4 contract scanner UI + camera drivers. Shares the ID scanner's AR overlay and hint capsule
// (:vision-ui ScannerOverlay) so both scanners look and behave the same; unused ID camera code is stripped
// by R8 (Android) and Kotlin/Native dead-code elimination (iOS). Published to Maven
// (ContractPageCameraView: the drop-in page camera for apps with their own capture screen).
apply(from = rootProject.file("gradle/publishing.gradle.kts"))

kotlin {
    explicitApi()
    jvmToolchain(17)
    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
        publishLibraryVariants("release")
    }
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "MyloContractScanner"
            isStatic = true
            export(project(":vision-a4"))
            export(project(":vision-core"))
        }
    }

    sourceSets {
        commonMain.dependencies {
            api(project(":vision-a4"))
            api(project(":vision-core"))
            implementation(project(":vision-ui"))
            implementation(libs.kotlinx.coroutines.core)
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.animation)
            implementation(compose.material3)
            implementation(compose.ui)
        }
        androidMain.dependencies {
            implementation(libs.camerax.core)
            implementation(libs.camerax.camera2)
            implementation(libs.camerax.lifecycle)
            implementation(libs.camerax.view)
            implementation(libs.kotlinx.coroutines.android)
        }
    }
}

android {
    namespace = "com.mylo.vision.a4.ui"
    compileSdk = 36
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
