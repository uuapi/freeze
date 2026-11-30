plugins {
    id("com.android.application")
}

android {
    namespace = "com.uuapi.freeze"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.uuapi.freeze"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false
            // A debug-signed release APK is directly installable; replace it with your own
            // signing config before publishing.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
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
}
