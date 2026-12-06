# Module consumer rules cover JNI (:core:native) and ML Kit (:feature:pairing).
# kotlinx.serialization ships its own rules; keep the vault's types stable across releases.
-keep,includedescriptorclasses class com.aiyu.relay.**$$serializer { *; }
-keepclassmembers class com.aiyu.relay.** { *** Companion; }
