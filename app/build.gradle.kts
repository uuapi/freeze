import java.util.Properties

plugins {
    id("com.android.application")
}

// ---------------------------------------------------------------------------
// Version
//
// CI resolves both values from git (see .github/workflows/build.yml) and passes
// them in as FREEZE_VERSION_CODE / FREEZE_VERSION_NAME; a local build can use
// -Pfreeze.versionCode=... / -Pfreeze.versionName=... instead. The fallback is
// kept above the last published versionCode so that a locally built APK can
// still be installed over an older release.
// ---------------------------------------------------------------------------
val fallbackVersionCode = 1000

val resolvedVersionCode: Int =
    (System.getenv("FREEZE_VERSION_CODE") ?: findProperty("freeze.versionCode") as String?)
        ?.toIntOrNull()
        ?: fallbackVersionCode

val resolvedVersionName: String =
    (System.getenv("FREEZE_VERSION_NAME") ?: findProperty("freeze.versionName") as String?)
        ?.takeIf { it.isNotBlank() }
        ?: "1.2.0"

// ---------------------------------------------------------------------------
// Signing
//
// A stable key is required: with the debug key every machine (and every CI run)
// produces a differently signed APK, and Android refuses to install an update
// over a package signed by another key. Provide the key through environment
// variables (CI) or local.properties (never commit it):
//
//   FREEZE_STORE_FILE      / freeze.storeFile
//   FREEZE_STORE_PASSWORD  / freeze.storePassword
//   FREEZE_KEY_ALIAS       / freeze.keyAlias
//   FREEZE_KEY_PASSWORD    / freeze.keyPassword
// ---------------------------------------------------------------------------
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

fun secret(environmentName: String, propertyName: String): String? =
    System.getenv(environmentName)?.takeIf { it.isNotEmpty() }
        ?: localProperties.getProperty(propertyName)?.takeIf { it.isNotEmpty() }

val keystorePath = secret("FREEZE_STORE_FILE", "freeze.storeFile")
val keystorePassword = secret("FREEZE_STORE_PASSWORD", "freeze.storePassword")
val keystoreAlias = secret("FREEZE_KEY_ALIAS", "freeze.keyAlias")
val keystoreKeyPassword = secret("FREEZE_KEY_PASSWORD", "freeze.keyPassword")

val releaseKeystoreFile = keystorePath?.let { rootProject.file(it) }
val hasReleaseKeystore = releaseKeystoreFile?.exists() == true &&
        !keystorePassword.isNullOrEmpty() &&
        !keystoreAlias.isNullOrEmpty()

// All-or-nothing, like the reference modules: a half-configured keystore is a mistake that must
// stop the build instead of silently producing a debug-signed APK.
val signingValues = listOf(keystorePath, keystorePassword, keystoreAlias)
val partiallyConfigured = signingValues.any { it.isNullOrEmpty() } && signingValues.any { !it.isNullOrEmpty() }
if (partiallyConfigured) {
    throw GradleException(
        "Freeze: release signing is partially configured. Set FREEZE_STORE_FILE, " +
            "FREEZE_STORE_PASSWORD and FREEZE_KEY_ALIAS together, or none of them. See README > 签名."
    )
}

if (!hasReleaseKeystore) {
    logger.warn(
        "Freeze: no release keystore configured (FREEZE_STORE_FILE / freeze.storeFile). " +
            "The release APK will be signed with the debug key, so it cannot be installed as an " +
            "upgrade over a build made on another machine or in another CI run. See README > 构建."
    )
}

android {
    namespace = "com.uuapi.freeze"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.uuapi.freeze"
        minSdk = 26
        targetSdk = 37
        versionCode = resolvedVersionCode
        versionName = resolvedVersionName
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = releaseKeystoreFile
                storePassword = keystorePassword
                keyAlias = keystoreAlias
                keyPassword = keystoreKeyPassword ?: keystorePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            // Wired up so the checked-in rules are actually applied if minification is ever
            // enabled; they are inert while isMinifyEnabled is false.
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    buildFeatures {
        // Used by Logs to keep per-request logging out of release builds.
        buildConfig = true
    }

    packaging {
        resources {
            // Keep the modern Xposed metadata files that live in src/main/resources.
            merges += "META-INF/xposed/*"
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    compileOnly("io.github.libxposed:api:102.0.0")

    testImplementation("junit:junit:4.13.2")
}
