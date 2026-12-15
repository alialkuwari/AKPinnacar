-keep class com.pinnacar.crypto.** { *; }
-keep class com.pinnacar.send.ShareActivity { *; }
-keep class com.pinnacar.send.MainActivity { *; }
-keep class androidx.security.crypto.** { *; }
-keep class com.google.crypto.tink.** { *; }
# AGP 8+ fails R8 on unresolved refs. Tink references Error Prone / JSR-305
# annotations that are compile-time only (CLASS retention) — not shipped on
# Android and never loaded at runtime. Official approach: targeted -dontwarn
# (see AGP 7+ release notes + mapping/release/missing_rules.txt). Do NOT use
# -ignorewarnings (blanket; discouraged). Do NOT add those jars as
# implementation — they are unused at runtime.
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn javax.annotation.concurrent.**
# CameraX / Play Integrity (R8 missing optional stubs).
-dontwarn androidx.camera.**
-dontwarn com.google.android.play.core.integrity.**
-keep class androidx.camera.** { *; }
