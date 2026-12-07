import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// Release signing from gitignored apps/android/keystore.properties (written by release.yml from the secrets).
val keystoreProps = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use(::load)
}

// The release's name and number: `version` and `build` of the root package.json, bumped by the release PR
// (scripts/set-version.mjs), so the app always matches the release it ships in.
val rootManifest = groovy.json.JsonSlurper().parse(rootProject.file("../../package.json")) as Map<*, *>

android {
    namespace = "com.aiyu.relay"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.aiyu.relay"
        minSdk = 31
        targetSdk = 37
        versionCode = maxOf(1, rootManifest["build"] as Int)
        versionName = rootManifest["version"] as String
    }

    // dev installs beside prod with its own package (so its own vault, keystore key and settings), its own
    // label, and talks only to the desktop's dev profile: port 9438 and the `_relaydev._tcp` mDNS type.
    flavorDimensions += "env"
    productFlavors {
        create("dev") {
            dimension = "env"
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
            buildConfigField("boolean", "DEV", "true")
            buildConfigField("int", "DEFAULT_PORT", "9438")
            buildConfigField("String", "MDNS_TYPE", "\"_relaydev._tcp\"")
            manifestPlaceholders["appLabel"] = "@string/app_name_dev"
        }
        create("prod") {
            dimension = "env"
            buildConfigField("boolean", "DEV", "false")
            buildConfigField("int", "DEFAULT_PORT", "9437")
            buildConfigField("String", "MDNS_TYPE", "\"_relay._tcp\"")
            manifestPlaceholders["appLabel"] = "@string/app_name"
        }
    }

    signingConfigs {
        keystoreProps.getProperty("storeFile")?.let { path ->
            create("release") {
                storeFile = rootProject.file(path)
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Without keystore.properties a local R8 build is debug-signed so it still installs; release.yml
            // always writes the file and checks it opens the keystore.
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

    packaging { jniLibs { useLegacyPackaging = true } }
}

dependencies {
    implementation(project(":core:strings"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:data"))
    implementation(project(":core:model"))
    implementation(project(":core:link"))
    implementation(project(":feature:devices"))
    implementation(project(":feature:pairing"))
    implementation(project(":feature:onboarding"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:battery"))
    implementation(project(":feature:calls"))
    implementation(project(":feature:notifications"))
    implementation(project(":feature:media"))
    implementation(project(":feature:photos"))
    implementation(project(":feature:apps"))
    implementation(project(":feature:screen"))
    implementation(project(":feature:clipboard"))
    implementation(project(":feature:share"))
    implementation(project(":feature:remote"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.profileinstaller)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
}
