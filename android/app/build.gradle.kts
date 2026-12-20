import io.gitlab.arturbosch.detekt.Detekt
import java.io.File
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.detekt)
    alias(libs.plugins.ktlint)
}

val repoRoot: File = rootProject.projectDir.parentFile

fun readPropertyFile(file: File): Map<String, String> {
    if (!file.isFile) {
        return emptyMap()
    }
    return file.readLines()
        .mapNotNull { rawLine ->
            val line = rawLine.trim().removePrefix("export ").trim()
            if (line.isEmpty() || line.startsWith("#")) {
                return@mapNotNull null
            }
            val separator = line.indexOf('=')
            if (separator <= 0) {
                return@mapNotNull null
            }
            val key = line.substring(0, separator).trim()
            val value = line.substring(separator + 1).trim().removeSurrounding("\"").removeSurrounding("'")
            key to value
        }
        .toMap()
}

val fileProperties: Map<String, String> =
    readPropertyFile(repoRoot.resolve(".env")) + readPropertyFile(rootProject.file("keystore.properties"))

fun buildProperty(vararg names: String): String =
    names.firstNotNullOfOrNull { System.getenv(it)?.takeIf(String::isNotBlank) }
        ?: names.firstNotNullOfOrNull { fileProperties[it]?.takeIf(String::isNotBlank) }
        ?: ""

val baseVersionName: String = repoRoot.resolve("VERSION")
    .takeIf(File::isFile)
    ?.readText()
    ?.trim()
    ?.takeIf(String::isNotEmpty)
    ?: "0.0.0"

val semanticVersion = Regex("""^(\d+)\.(\d+)\.(\d+)""").find(baseVersionName)
    ?: error("VERSION must start with a semantic version: $baseVersionName")
val (major, minor, patch) = semanticVersion.destructured
val derivedVersionCode: Int = major.toInt() * 10_000 + minor.toInt() * 100 + patch.toInt()

val gitShortHash: String = providers.exec {
    workingDir = repoRoot
    commandLine("git", "rev-parse", "--short", "HEAD")
    isIgnoreExitValue = true
}.standardOutput.asText.map { output -> output.trim().ifEmpty { "nogit" } }.get()

fun String.asBuildConfigString(): String = "\"" + replace("\\", "\\\\").replace("\"", "\\\"") + "\""

// Android string resources treat a bare quote or apostrophe as a formatting
// delimiter and drop it, and a bare backslash starts an escape. JSON values need
// all three escaped so the compiled string stays valid JSON.
fun String.asResourceText(): String = replace("\\", "\\\\")
    .replace("\"", "\\\"")
    .replace("'", "\\'")
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")

val sentryDsn: String = buildProperty("SENTRY_ANDROID_DSN", "SENTRY_DSN")
val sentryEnvironment: String = buildProperty("SENTRY_ENVIRONMENT")
val passkeyRpId: String = buildProperty("PASSKEY_RP_ID")
val assetStatements: String = if (passkeyRpId.isBlank()) {
    "[]"
} else {
    val site = (if (passkeyRpId.contains("://")) passkeyRpId else "https://$passkeyRpId").trimEnd('/')
    """[{"relation":["delegate_permission/common.get_login_creds"],"target":{"namespace":"web","site":"$site"}}]"""
}

val releaseKeystore: File? = buildProperty("ANDROID_KEYSTORE_PATH", "storeFile")
    .takeIf(String::isNotBlank)
    ?.let { path -> File(path).let { if (it.isAbsolute) it else repoRoot.resolve(path) } }
    ?.takeIf(File::isFile)
val releaseKeystorePassword: String = buildProperty("ANDROID_KEYSTORE_PASSWORD", "storePassword")
val releaseKeyAlias: String = buildProperty("ANDROID_KEY_ALIAS", "keyAlias")
val releaseKeyPassword: String = buildProperty("ANDROID_KEY_PASSWORD", "keyPassword")
    .ifBlank { releaseKeystorePassword }
val hasReleaseSigning: Boolean =
    releaseKeystore != null && releaseKeystorePassword.isNotBlank() && releaseKeyAlias.isNotBlank()

android {
    namespace = "ru.tinyops.deepreader"
    compileSdk = 36

    defaultConfig {
        applicationId = "ru.tinyops.deepreader"
        minSdk = 34
        targetSdk = 36
        versionCode = derivedVersionCode
        versionName = baseVersionName

        buildConfigField("String", "SENTRY_ANDROID_DSN", sentryDsn.asBuildConfigString())
        buildConfigField("String", "SENTRY_ENVIRONMENT", sentryEnvironment.asBuildConfigString())
        resValue("string", "asset_statements", assetStatements.asResourceText())

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = releaseKeystore
                storePassword = releaseKeystorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            versionNameSuffix = "+$gitShortHash"
            // Emulators run x86_64, physical devices arm64-v8a.
            ndk {
                abiFilters += listOf("arm64-v8a", "x86_64")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // youtubedl-android ships one set of ~50-70 MB native binaries per ABI.
            ndk {
                abiFilters += "arm64-v8a"
            }
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            // youtubedl-android runs the bundled Python and FFmpeg executables
            // from nativeLibraryDir, so Android must extract the .so files to
            // disk. Compressed in-APK loading (the AGP 8 default) breaks it.
            useLegacyPackaging = true
        }
    }

    lint {
        abortOnError = true
        checkDependencies = false
        warningsAsErrors = false
    }
}

gradle.taskGraph.whenReady {
    val releaseTasks = setOf("assembleRelease", "bundleRelease", "packageRelease")
    if (allTasks.any { it.project == project && it.name in releaseTasks } && !hasReleaseSigning) {
        throw GradleException(
            "Release signing is not configured: provide ANDROID_KEYSTORE_PATH, " +
                "ANDROID_KEYSTORE_PASSWORD and ANDROID_KEY_ALIAS"
        )
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

dependencies {
    implementation(project(":core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.navigation.compose)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.work)
    implementation(libs.androidx.hilt.navigation.compose)
    ksp(libs.androidx.hilt.compiler)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.datastore.core)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.tink.android)

    implementation(libs.okhttp)
    implementation(libs.retrofit)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.jsoup)
    implementation(libs.readability4j)

    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)

    implementation(libs.youtubedl.android.library)
    implementation(libs.youtubedl.android.ffmpeg)

    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    implementation(libs.sentry.android)
    implementation(libs.sentry.okhttp)
    implementation(libs.sentry.compose.android)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
    testImplementation(libs.robolectric)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.androidx.room.testing)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlin.test)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
}

detekt {
    buildUponDefaultConfig = true
    config.setFrom(rootProject.file("detekt.yml"))
    parallel = true
}

tasks.withType<Detekt>().configureEach {
    jvmTarget = "17"
}

ktlint {
    android.set(true)
}
