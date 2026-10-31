# Ktor/OkHttp optional platform integrations not present on Android
-dontwarn org.slf4j.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn java.lang.management.**

# ML Kit (Firebase components) creates its registrars by reflection from manifest meta-data.
# Without this R8 drops their no-arg constructors and the scanner component is never registered
# (NPE in getClient() in minified builds).
-keep class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
