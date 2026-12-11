# Compose / Material3
-dontwarn androidx.compose.**
-keep class androidx.compose.** { *; }

# ZXing QR encoding
-keep class com.google.zxing.** { *; }

# Keep pin crypto wire types if reflected
-keep class com.pinrouter.crypto.** { *; }

# EncryptedSharedPreferences / Tink
-keep class androidx.security.crypto.** { *; }
-keep class com.google.crypto.tink.** { *; }
