# Add project specific ProGuard rules here.
# By default, the flags in this file are appended to flags specified
# in the module's build.gradle.kts.

# OkHttp / Okio
-dontwarn okhttp3.**
-dontwarn okio.**

# OSMDroid
-dontwarn org.osmdroid.**
