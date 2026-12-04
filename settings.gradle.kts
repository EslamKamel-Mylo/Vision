pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "Vision"

include(":vision-core")
include(":vision-opencv")
include(":vision-camera")
include(":vision-ui")
include(":vision-a4")
include(":vision-a4-ui")
include(":vision-documents")
include(":vision-nid-capture")
include(":verify-client")
include(":sample-android")
include(":sample-ios-framework")
