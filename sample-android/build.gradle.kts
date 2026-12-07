import java.util.Properties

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
        // ClariVision verification server the NID check verifies with: the development Mac's Wi-Fi
        // address by default (phones on the same network). The emulator reaches the Mac at 10.0.2.2
        // (-Pclarivision.server.url=http://10.0.2.2:8000); it can also be edited when verification fails.
        buildConfigField("String", "VERIFY_BASE_URL", "\"${findProperty("clarivision.server.url") ?: "http://192.168.1.3:8000"}\"")
    }
    buildTypes {
        debug {
            // Demo only: the company API key the sample uses in place of a backend to create sessions and
            // read results (DemoBackend.kt). From local.properties (git-ignored):
            //   clarivision.demoApiKey=cvk_...      (server: make company NAME="Demo" CREDIT=100)
            // A real app never holds an API key: its backend creates the session and passes on the token.
            buildConfigField("String", "DEMO_API_KEY", "\"${demoApiKey()}\"")
        }
        release {
            buildConfigField("String", "DEMO_API_KEY", "\"\"") // never in a release build
            isMinifyEnabled = true
            isShrinkResources = true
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

fun demoApiKey(): String {
    val file = rootProject.file("local.properties")
    if (!file.isFile) return ""
    val props = Properties().apply { file.inputStream().use { load(it) } }
    return props.getProperty("clarivision.demoApiKey").orEmpty().trim()
}

dependencies {
    implementation(project(":vision-ui"))
    implementation(project(":vision-nid-capture"))
    implementation(project(":vision-a4-ui"))
    implementation(project(":vision-opencv"))
    implementation(project(":verify-client"))
    // The verify client's OkHttp engine, built here so Chucker can inspect the server round-trip.
    implementation(libs.ktor.client.okhttp)
    debugImplementation(libs.chucker)
    releaseImplementation(libs.chucker.no.op)
    implementation(libs.androidx.activity.compose)
    implementation(compose.material3)
    implementation(compose.foundation)
    implementation(compose.ui)
}
