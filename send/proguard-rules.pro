-keep class com.pinnacar.crypto.** { *; }
-keep class com.pinnacar.send.ShareActivity { *; }
-keep class com.pinnacar.send.MainActivity { *; }
-keep class androidx.security.crypto.** { *; }
-keep class com.google.crypto.tink.** { *; }
# Tink references optional annotations not on the Android runtime classpath.
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**
-dontwarn javax.annotation.concurrent.**
