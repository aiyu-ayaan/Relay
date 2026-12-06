plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.aiyu.relay.core.model"
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
}
