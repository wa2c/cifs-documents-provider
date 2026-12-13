# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.kts.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Shrink and optimize only. Do not obfuscate.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable

# Libraries that load their own classes by name or reflection
-keep class org.apache.commons.vfs2.** { *; }
-keep class org.apache.commons.net.** { *; }
-keep class org.apache.commons.logging.** { *; }
-keep class com.jcraft.jsch.** { *; }
-keep class org.bouncycastle.**.provider.** { *; }
-keep class com.hierynomus.smbj.auth.** { *; }
-keep class net.engio.mbassy.** { *; }
-keepclassmembers class com.hierynomus.** {
    @net.engio.mbassy.listener.Handler *;
}

# Android 8.x has its own org.apache.http classes. Merging ours with other classes causes VerifyError.
-keep class org.apache.http.** { *; }

# Optional dependencies not included in the app
-dontwarn java.rmi.**,javax.el.**,javax.naming.**,org.ietf.jgss.**
-dontwarn org.apache.**,org.bouncycastle.**,org.slf4j.**,com.jcraft.jsch.**
