import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val versionPropsFile = rootProject.file("version.properties")
val localPropsFile = rootProject.file("local.properties")
val localProps = Properties().apply {
    if (localPropsFile.exists()) {
        localPropsFile.inputStream().use { load(it) }
    }
}

fun resolveSigningParam(name: String): String? {
    return System.getenv(name)?.trim()?.takeIf { it.isNotEmpty() }
        ?: (project.findProperty(name) as? String)?.trim()?.takeIf { it.isNotEmpty() }
        ?: localProps.getProperty(name)?.trim()?.takeIf { it.isNotEmpty() }
}

val releaseKeystorePath = resolveSigningParam("KEYSTORE_FILE") ?: "wadrivesync.keystore"
val releaseKeystoreFile = file(releaseKeystorePath)
val releaseStorePassword = resolveSigningParam("KEYSTORE_PASSWORD")
val releaseKeyAlias = resolveSigningParam("KEY_ALIAS") ?: "wadrivesync"
val releaseKeyPassword = resolveSigningParam("KEY_PASSWORD") ?: releaseStorePassword
val hasConfiguredReleaseSigning = releaseKeystoreFile.exists() &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()
val versionProps = Properties().apply {
    if (versionPropsFile.exists()) {
        versionPropsFile.inputStream().use { load(it) }
    }
}

fun resolveGitCommitCount(): Int? {
    return runCatching {
        val process = ProcessBuilder("git", "rev-list", "--count", "HEAD")
            .directory(rootProject.projectDir)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText().trim()
        process.waitFor()
        output.toIntOrNull()?.takeIf { it > 0 }
    }.getOrNull()
}

val explicitBuildNumber = (project.findProperty("buildNumber") as? String)?.toIntOrNull()
    ?: (project.findProperty("BUILD_NUMBER") as? String)?.toIntOrNull()
val buildNumber = explicitBuildNumber
    ?: versionProps.getProperty("VERSION_CODE")?.toIntOrNull()
    ?: resolveGitCommitCount()
    ?: 15
val appVersionName = if (explicitBuildNumber != null) {
    "1.0.$buildNumber"
} else {
    versionProps.getProperty("VERSION_NAME")?.trim()?.takeIf { it.isNotEmpty() }
        ?: "1.0.$buildNumber"
}

android {
    namespace = "com.veltz_org.wadrivesync"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.veltz_org.wawebdrivesync"
        minSdk = 26
        targetSdk = 35
        versionCode = buildNumber
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            if (hasConfiguredReleaseSigning) {
                storeFile = releaseKeystoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        debug {
            if (hasConfiguredReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        release {
            isMinifyEnabled = false
            if (hasConfiguredReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    sourceSets {
        getByName("test") {
            resources.srcDir("src/main/assets")
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.9.3")

    implementation(platform("androidx.compose:compose-bom:2024.10.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("org.json:json:20240303")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
