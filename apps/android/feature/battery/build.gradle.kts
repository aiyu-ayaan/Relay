plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.aiyu.relay.feature.battery"
}

dependencies {
    implementation(project(":core:link"))
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
}
