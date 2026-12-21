# ==============================================================================
# BootDroid Release R8 / ProGuard Configuration
# ==============================================================================
# R8 full-mode shrinking, obfuscation, and optimization are active in release
# builds (`isMinifyEnabled = true`, `isShrinkResources = true`).
#
# Intentionally OMITTED directives:
# - `-repackageclasses` & `-overloadaggressively`: omitted to avoid package
#   visibility collisions or method-signature overload issues with Compose/Room.
# - Google Mobile Ads / AdMob rules: omitted because AdMob is not used.
# ==============================================================================

# Strip verbose and debug Android Log calls in release builds.
# Verified zero `android.util.Log` calls remain in `app/src/` (BootDroid uses
# RedactedLogBuffer), so stripping library/transitive Log.v/Log.d has no side effects.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static boolean isLoggable(java.lang.String, int);
}

# Preserve Room Database, generated _Impl classes, and Entity models
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**

# Optional JVM TLS providers probed via reflection by OkHttp 4.10.0 on non-Android JVMs
-dontwarn org.bouncycastle.jsse.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**

# Preserve line numbers for crash diagnostics without leaking local build paths
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
