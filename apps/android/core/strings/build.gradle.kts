plugins {
    alias(libs.plugins.android.library)
}

// Every user-visible string of the app, and nothing else (hard rule 6). Translations go in values-<lang>/.
android {
    namespace = "com.aiyu.relay.core.strings"
}
