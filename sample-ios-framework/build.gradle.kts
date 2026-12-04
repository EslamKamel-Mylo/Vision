plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

// The Kotlin framework of the iOS test app (sample-ios): the SDK UI (:vision-ui, which still builds
// its own MyloVision framework for SDK users) plus the ClariVision verification client, in one
// framework because a Swift app can only link one Kotlin/Native runtime. Not published.
kotlin {
    jvmToolchain(17)
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "MyloVision"
            isStatic = true
            export(project(":vision-core"))
            export(project(":vision-camera"))
            export(project(":vision-ui"))
            export(project(":verify-client"))
        }
    }

    sourceSets {
        iosMain.dependencies {
            api(project(":vision-core"))
            api(project(":vision-camera"))
            api(project(":vision-ui"))
            api(project(":verify-client"))
        }
    }
}
