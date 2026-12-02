# Conservative R8/ProGuard rules for the Syna release build.
#
# The release build is minified and resource-shrunk. Syna's Kotlin layer talks
# to Rust through UniFFI, which uses JNA reflection over native structures, and
# the UI depends on Compose runtime reflection. Keep those boundaries intact
# rather than relying on incidental reachability.
#
# Verify changes with:
#   ./gradlew :app:assembleRelease :app:verifyReleaseConfig
# and test the resulting APK on a physical device before distribution.

# Preserve annotations and metadata used by R8, Compose, serialization and
# crash deobfuscation.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,MethodParameters,Exceptions
-keep class kotlin.Metadata { *; }

# ---------------------------------------------------------------------------
# JNI / UniFFI / JNA
# ---------------------------------------------------------------------------

# Native method names are part of the JNI contract.
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# JNA resolves interfaces, callbacks, Structure subclasses and their fields by
# reflection. Keep the whole binding rather than guessing which members R8 can
# safely remove.
-keep class com.sun.jna.** { *; }
-keep class * extends com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.Structure { *; }
-keepclassmembers class * implements com.sun.jna.Callback { *; }
-keepclassmembers class * extends com.sun.jna.PointerType { *; }

# Generated UniFFI bindings live in com.syna.core. Keep them and their
# generated companion/serializer shapes.
-keep class com.syna.core.** { *; }
-keepclassmembers class com.syna.core.** { *; }
-keep,includedescriptorclasses class com.syna.core.**$$* { *; }

# JNA pulls in optional desktop-only classes. They are never used on Android.
-dontwarn java.awt.**
-dontwarn javax.swing.**
-dontwarn javax.imageio.**
-dontwarn java.beans.**
-dontwarn com.sun.jna.platform.**

# ---------------------------------------------------------------------------
# Compose
# ---------------------------------------------------------------------------

# Compose libraries ship consumer rules, but keep the runtime reflection
# surface and composable entry points explicitly. This is intentionally
# conservative; resource shrinking still applies.
-keep class androidx.compose.runtime.** { *; }
-keep class androidx.compose.ui.platform.** { *; }
-keepclassmembers class * {
    @androidx.compose.runtime.Composable <methods>;
}
-dontwarn androidx.compose.**

# ---------------------------------------------------------------------------
# kotlinx.serialization
# ---------------------------------------------------------------------------

# Official kotlinx.serialization guidance: serializers are looked up through
# generated Companions, so keep those members and the generated serializer
# classes for app models.
-keepattributes *Annotation*,InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.syna.**$$serializer { *; }
-keepclassmembers class com.syna.** {
    *** Companion;
}
-keepclasseswithmembers class com.syna.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-dontwarn kotlinx.serialization.**

# ---------------------------------------------------------------------------
# ZXing / embedded scanner
# ---------------------------------------------------------------------------

# ZXing supports several barcode formats and the embedded scanner inflates
# activities by name. Keep both packages.
-keep class com.google.zxing.** { *; }
-keep class com.journeyapps.barcodescanner.** { *; }
-keepclassmembers class com.journeyapps.barcodescanner.** { *; }
-dontwarn com.google.zxing.**

# ---------------------------------------------------------------------------
# AndroidX FileProvider
# ---------------------------------------------------------------------------

# FileProvider is instantiated by the framework from the manifest and exposes
# attachment URIs through ContentResolver.
-keep class androidx.core.content.FileProvider { *; }
-keep class androidx.core.content.FileProvider$* { *; }

# ---------------------------------------------------------------------------
# Networking / coroutines / misc
# ---------------------------------------------------------------------------

# OkHttp and coroutines ship their own consumer rules; these only silence
# optional-platform references that are absent on Android.
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}
