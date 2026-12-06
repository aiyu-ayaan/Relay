plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.aiyu.relay.core.link"
    buildFeatures { buildConfig = true }
    defaultConfig { buildConfigField("int", "DEFAULT_PORT", "9437") }
    // A debug build talks to the desktop's dev profile, never to an installed Relay.
    buildTypes { debug { buildConfigField("int", "DEFAULT_PORT", "9438") } }
}

dependencies {
    api(project(":core:data"))
    implementation(project(":core:native"))
    implementation(project(":core:strings"))
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.androidx.core.ktx)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    testImplementation(libs.junit)
}
