plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.aiyu.relay.core.listener"
}

dependencies {
    implementation(project(":core:strings"))
    implementation(libs.androidx.core.ktx)
    testImplementation(libs.junit)
}
