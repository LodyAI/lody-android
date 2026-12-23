# Add rules only when a chosen dependency requires them.

# JNA (used by UniFFI 0.32.2 Kotlin bindings for lody-mobile-uniffi)
-keep class com.sun.jna.** { *; }
-keepclassmembers class * extends com.sun.jna.** { *; }
-keepclassmembers class com.sun.jna.Native { *; }
-keepclassmembers class com.sun.jna.Callback { *; }
-keepclassmembers class com.sun.jna.Pointer { *; }
-keepclassmembers class com.sun.jna.Structure {
    public <fields>;
    protected <fields>;
}
-dontwarn java.awt.**
-dontwarn com.sun.jna.**

# UniFFI generated Kotlin bindings and native callback structs
-keep class uniffi.lody_mobile_uniffi.** { *; }
-keepclassmembers class uniffi.lody_mobile_uniffi.** { *; }
-keepnames class uniffi.lody_mobile_uniffi.**
-keepclassmembers class * implements com.sun.jna.Structure$ByValue { *; }
-keepclassmembers class * implements com.sun.jna.Structure$ByReference { *; }
-keepclassmembers class * implements com.sun.jna.Callback { *; }

# Both Rust HTTPS clients resolve the platform verifier by JNI name.
-keep,includedescriptorclasses class org.rustls.platformverifier.** { *; }
-keep class app.lody.android.runtime.rust.AndroidTls { *; }
