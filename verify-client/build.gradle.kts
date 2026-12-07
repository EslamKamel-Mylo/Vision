import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.IOException
import java.net.URI
import org.openapitools.generator.gradle.plugin.tasks.GenerateTask

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.openapi.generator)
}

// Client for the ClariVision verification server (clarivision-server): Ktor + kotlinx.serialization.
// The models are generated from openapi/clarivision-verify.json on every build (never edited by hand, never
// committed); ClariVisionVerifyClient (phone) and ClariVisionCompanyClient (backend/demo) are the small
// hand-written facade. The facade makes its four calls with Ktor directly: the generated API classes can
// set only one bearer token, and the server has two (API key, upload token).
//
//   ./gradlew :verify-client:refreshOpenApiSpec            # re-download the spec from a running server
//   ./gradlew :verify-client:refreshOpenApiSpec -Pclarivision.server.url=http://host:8000
//
// Not published yet (publishing is deferred), so gradle/publishing.gradle.kts is not applied.

val specFile = layout.projectDirectory.file("openapi/clarivision-verify.json")
val generatedDir = layout.buildDirectory.dir("generated/openapi")

val generateVerifyApi = tasks.register<GenerateTask>("generateVerifyApi") {
    group = "openapi"
    description = "Generates the ClariVision Verify API client and models from openapi/clarivision-verify.json."
    generatorName.set("kotlin")
    library.set("multiplatform")
    inputSpec.set(specFile.asFile.absolutePath)
    outputDir.set(generatedDir.get().asFile.absolutePath)
    packageName.set("com.clarivision.verify.generated")
    apiPackage.set("com.clarivision.verify.generated.api")
    modelPackage.set("com.clarivision.verify.generated.model")
    // Only the sources: the build, tests and docs come from this module.
    globalProperties.set(mapOf("apis" to "", "models" to "", "supportingFiles" to ""))
    generateApiTests.set(false)
    generateModelTests.set(false)
    generateApiDocumentation.set(false)
    generateModelDocumentation.set(false)
    configOptions.set(
        mapOf(
            "dateLibrary" to "string",
            "enumUnknownDefaultCase" to "true",
            "omitGradleWrapper" to "true",
            "omitGradlePluginVersions" to "true",
            "sourceFolder" to "src/commonMain/kotlin",
        ),
    )
    // Plain strings: no kotlinx-datetime / uuid dependency for an id and a few timestamps. Untyped
    // values (FastAPI's ValidationError.input, /health) stay raw JSON so kotlinx.serialization can read them.
    typeMappings.set(
        mapOf(
            "UUID" to "kotlin.String", "uuid" to "kotlin.String", "DateTime" to "kotlin.String",
            "AnyType" to "JsonElement",
        ),
    )
    importMappings.set(mapOf("JsonElement" to "kotlinx.serialization.json.JsonElement"))
    inputs.file(specFile)
}

tasks.register("refreshOpenApiSpec") {
    group = "openapi"
    description = "Downloads the OpenAPI spec from a running clarivision-server into openapi/clarivision-verify.json."
    val baseUrl = providers.gradleProperty("clarivision.server.url").orElse("http://localhost:8000")
    val target = specFile.asFile
    doLast {
        val url = "${baseUrl.get().trimEnd('/')}/openapi.json"
        val text = try {
            URI(url).toURL().readText()
        } catch (e: IOException) {
            throw GradleException("Could not read $url. Start the server (`make api` in clarivision-server) or pass -Pclarivision.server.url=...", e)
        }
        // Pretty-printed so spec changes review well in diffs.
        val pretty = groovy.json.JsonOutput.prettyPrint(text)
        target.writeText(pretty + "\n")
        logger.lifecycle("Wrote ${target.relativeTo(rootDir)} from $url")
    }
}

kotlin {
    // No explicitApi(): the generated sources declare everything with default (public) visibility.
    jvmToolchain(17)
    androidTarget {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
    }
    iosArm64()
    iosSimulatorArm64()

    sourceSets {
        commonMain {
            kotlin.srcDir(generateVerifyApi.map { generatedDir.get().dir("src/commonMain/kotlin") })
            dependencies {
                api(libs.ktor.client.core)
                implementation(libs.ktor.client.content.negotiation)
                implementation(libs.ktor.serialization.kotlinx.json)
                api(libs.kotlinx.serialization.json)
                implementation(libs.kotlinx.coroutines.core)
            }
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.ktor.client.mock)
            implementation(libs.kotlinx.coroutines.test)
        }
        androidMain.dependencies { implementation(libs.ktor.client.okhttp) }
        iosMain.dependencies { implementation(libs.ktor.client.darwin) }
    }
}

android {
    namespace = "com.clarivision.verify"
    compileSdk = 36
    defaultConfig { minSdk = 24 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

// Opt-in live test (LiveServerTest): -Pclarivision.live.url=http://localhost:8000 -Pclarivision.live.key=cvk_...
tasks.withType<Test>().configureEach {
    providers.gradleProperty("clarivision.live.url").orNull?.let { systemProperty("clarivision.live.url", it) }
    providers.gradleProperty("clarivision.live.key").orNull?.let { systemProperty("clarivision.live.key", it) }
    testLogging { showStandardStreams = providers.gradleProperty("clarivision.live.url").isPresent }
}
