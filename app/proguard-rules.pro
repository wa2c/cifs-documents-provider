# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.kts.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Shrink and optimize only. Do not obfuscate (rename) classes and members.
-dontobfuscate

# Preserve the line number information for debugging stack traces.
-keepattributes SourceFile,LineNumberTable
# Hide the original source file name.
-renamesourcefileattribute SourceFile

-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,Exceptions

# ============================================================
# Apache Commons VFS2
#   VFS.getManager() instantiates StandardFileSystemManager by class name,
#   which reads org/apache/commons/vfs2/impl/providers.xml (relative to its package)
#   and instantiates the providers listed there by class name.
# ============================================================
-keep class org.apache.commons.vfs2.** { *; }
-dontwarn org.apache.commons.vfs2.**
# Dependencies of the WebDAV/HTTP providers (unused by this app)
-dontwarn org.apache.http.**
-dontwarn org.apache.jackrabbit.**
-dontwarn javax.naming.**

# Checked by name in providers.xml (<if-available class-name="..."/>)
-keepnames class org.apache.commons.net.ftp.FTPFile

# ============================================================
# Apache Commons Net (FTP / FTPS)
#   FTP file entry parsers are resolved by key / class name.
# ============================================================
-keep class org.apache.commons.net.** { *; }
-dontwarn org.apache.commons.net.**

# ============================================================
# Apache Commons Logging (used by VFS2)
#   LogFactory discovers its implementation by class name.
# ============================================================
-keep class org.apache.commons.logging.** { *; }
-dontwarn org.apache.commons.logging.**
-dontwarn org.apache.logging.log4j.**

# ============================================================
# JSch (SFTP)
#   Ciphers, MACs, key exchanges, signatures, etc. are loaded by class name
#   from JSch.config (Class.forName).
# ============================================================
-keep class com.jcraft.jsch.** { *; }
-dontwarn com.jcraft.jsch.**

# ============================================================
# BouncyCastle (used by jcifs-ng, smbj, JSch)
#   JCA provider registers algorithm implementations by class name.
# ============================================================
-keep class org.bouncycastle.jce.provider.** { *; }
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.bouncycastle.pqc.jcajce.provider.** { *; }
-dontwarn org.bouncycastle.**

# ============================================================
# SMBJ
#   SmbConfig loads authenticator factories by class name.
#   Internal events are dispatched by mbassador to @Handler methods via reflection.
# ============================================================
-keep class com.hierynomus.smbj.auth.** { *; }
-keepclassmembers class com.hierynomus.** {
    @net.engio.mbassy.listener.Handler *;
}
-dontwarn org.ietf.jgss.**

# mbassador (event bus used by SMBJ)
-keep class net.engio.mbassy.** { *; }
-dontwarn net.engio.mbassy.**
-dontwarn javax.el.**

# ============================================================
# DCE/RPC (used with SMBJ for share enumeration)
# ============================================================
-dontwarn java.rmi.**

# ============================================================
# Logging facades not present on Android
# ============================================================
-dontwarn org.slf4j.**
