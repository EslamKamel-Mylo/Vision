plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

android {
    namespace = "com.mylo.vision.sample"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.mylo.vision.sample"
        minSdk = 24
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        // OpenCV ships native libs for 4 ABIs (~135 MB). Phones are ARM; keep x86_64 out of the
        // universal APK (use an App Bundle in production so each device downloads only its ABI).
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        // FLAG_SECURE blocks screenshots/screen recording of ID screens. Off in the sample so results
        // can be recorded for demos; production apps should enable it (pass -Psecure.screens=true).
        buildConfigField("boolean", "SECURE_SCREENS", (findProperty("secure.screens") ?: "false").toString())
        // ClariVision verification server for the NID check's "Verify with Server". 10.0.2.2 is the host
        // machine from the emulator; on a phone pass the Mac's Wi-Fi address (-Pclarivision.server.url=...)
        // or edit it on the completed screen.
        buildConfigField("String", "VERIFY_BASE_URL", "\"${findProperty("clarivision.server.url") ?: "http://10.0.2.2:8000"}\"")
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":vision-ui"))
    implementation(project(":vision-nid-capture"))
    implementation(project(":vision-a4-ui"))
    implementation(project(":vision-opencv"))
    implementation(project(":verify-client"))
    implementation(libs.androidx.activity.compose)
    implementation(compose.material3)
    implementation(compose.foundation)
    implementation(compose.ui)
}
