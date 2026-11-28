// Shared Maven publishing for SDK modules. Apply with: apply(from = rootProject.file("gradle/publishing.gradle.kts"))
// Kotlin Multiplatform creates one publication per target (android release AAR, jvm, iosArm64,
// iosSimulatorArm64) plus the root "kotlinMultiplatform" publication that apps depend on.
import java.util.Properties

apply(plugin = "maven-publish")

group = providers.gradleProperty("vision.group").getOrElse("com.mylo.vision")
version = providers.gradleProperty("vision.version").getOrElse("0.1.0-SNAPSHOT")

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use(::load)
}

extensions.configure<PublishingExtension> {
    publications.withType<MavenPublication>().configureEach {
        pom {
            name.set(project.name)
            description.set("Mylo Vision SDK: on-device Egyptian national ID and A4 document scanning")
        }
    }
    repositories {
        val url = providers.gradleProperty("vision.publish.url").orNull?.takeIf { it.isNotBlank() }
        if (url != null) {
            maven {
                name = "remote"
                setUrl(url)
                credentials {
                    username = localProps.getProperty("GIT_USERNAME") ?: System.getenv("GITHUB_USERNAME")
                    password = localProps.getProperty("GIT_TOKEN") ?: System.getenv("GITHUB_TOKEN")
                }
            }
        }
    }
}
