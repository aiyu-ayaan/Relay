# ML Kit creates its registrars by reflection from the manifest; R8 full mode needs the constructor kept.
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
