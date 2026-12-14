# Compose / Material3
-dontwarn androidx.compose.**
-keep class androidx.compose.** { *; }

# ZXing QR encoding
-keep class com.google.zxing.** { *; }

# Keep pin crypto wire types if reflected
-keep class com.pinnacar.crypto.** { *; }

# EncryptedSharedPreferences / Tink
-keep class androidx.security.crypto.** { *; }
-keep class com.google.crypto.tink.** { *; }
# Tink references optional annotations not on the Android runtime classpath.
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn javax.annotation.concurrent.**
