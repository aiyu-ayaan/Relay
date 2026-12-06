plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// The version comes from the root package.json, like Switchboard.
val appVersion: String = (groovy.json.JsonSlurper().parse(rootProject.file("../../package.json")) as Map<*, *>)["version"] as String? ?: "0.1.0"

android {
    namespace = "com.aiyu.relay"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.aiyu.relay"
        minSdk = 31
        targetSdk = 37
        versionCode = 1
        versionName = appVersion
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

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // shortcut: signed with the debug key until release signing lands (M7), so R8 builds install for testing.
            signingConfig = signingConfigs.getByName("debug")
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
